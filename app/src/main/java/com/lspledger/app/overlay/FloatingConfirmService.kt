package com.lspledger.app.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.lspledger.app.data.AppPreferences
import com.lspledger.app.data.CategoryEntity
import com.lspledger.app.data.LedgerRepository
import com.lspledger.app.data.RecordType
import com.lspledger.app.data.formatCents
import com.lspledger.app.engine.BgeOnlineClassifier
import com.lspledger.app.engine.LocalSlmEngine
import com.lspledger.app.engine.LocalSlmResult
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.roundToLong

/**
 * Lightweight in-process rendezvous between BillIngestProvider (starts AI at t=0ms)
 * and FloatingConfirmService (pops up gracefully at t=1200ms and attaches to the in-flight AI result).
 */
object PendingAiTracker {
    private val lock = Any()
    private val results = HashMap<Long, LocalSlmResult>()
    private val listeners = HashMap<Long, (LocalSlmResult) -> Unit>()

    fun deliver(requestId: Long, result: LocalSlmResult) {
        val listener: ((LocalSlmResult) -> Unit)?
        synchronized(lock) {
            listener = listeners.remove(requestId)
            if (listener == null) {
                if (results.size > 16) results.clear()
                results[requestId] = result
            }
        }
        listener?.invoke(result)
    }

    fun attach(requestId: Long, onResult: (LocalSlmResult) -> Unit) {
        val immediate: LocalSlmResult?
        synchronized(lock) {
            immediate = results.remove(requestId)
            if (immediate == null) {
                listeners[requestId] = onResult
            }
        }
        if (immediate != null) {
            onResult(immediate)
        }
    }

    fun cancel(requestId: Long) {
        synchronized(lock) {
            listeners.remove(requestId)
            results.remove(requestId)
        }
    }
}

/**
 * Full-width bottom-docked frosted glass confirmation sheet.
 * Uses native Android 12+ WindowManager FLAG_BLUR_BEHIND for real-time glass blur,
 * flush bottom edge docking, drag handle, and crisp vector icons on every category chip.
 */
class FloatingConfirmService : Service() {

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var isDismissing = false
    private var overlayGeneration = 0
    private val mainHandler = Handler(Looper.getMainLooper())
    private val slmExecutor = Executors.newSingleThreadExecutor()
    private val keepAliveTimeoutRunnable = Runnable {
        if (overlayView == null) {
            stopSelf()
        }
    }

    private val hyperOsEaseOut = PathInterpolator(0.2f, 0.9f, 0.2f, 1.0f)
    private val hyperOsEaseIn = PathInterpolator(0.4f, 0.0f, 0.8f, 0.6f)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            if (overlayView == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        when (intent.action) {
            ACTION_AI_KEEPALIVE -> {
                // Keep Service active briefly while background AI runs so HyperOS GreezeManager cannot freeze the process
                mainHandler.removeCallbacks(keepAliveTimeoutRunnable)
                mainHandler.postDelayed(keepAliveTimeoutRunnable, 15_000L)
                return START_NOT_STICKY
            }
            ACTION_AI_RELEASE -> {
                mainHandler.removeCallbacks(keepAliveTimeoutRunnable)
                if (overlayView == null) stopSelf(startId)
                return START_NOT_STICKY
            }
        }
        mainHandler.removeCallbacks(keepAliveTimeoutRunnable)
        if (!Settings.canDrawOverlays(this)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val source = intent.getStringExtra(EXTRA_SOURCE) ?: "AUTO"
        val rawText = intent.getStringExtra(EXTRA_RAW_TEXT) ?: ""
        val amountCents = intent.getLongExtra(EXTRA_AMOUNT_CENTS, 0L)
        val type = RecordType.fromDb(intent.getStringExtra(EXTRA_TYPE) ?: RecordType.EXPENSE.dbValue)
        val suggestedCategory = intent.getStringExtra(EXTRA_CATEGORY) ?: "其他支出"
        val autoRunLocalAi = intent.getBooleanExtra(EXTRA_AUTO_RUN_AI, false)
        val pendingAiRequestId = intent.getLongExtra(EXTRA_PENDING_AI_REQ_ID, -1L)

        removeCurrentOverlayImmediate()
        isDismissing = false
        overlayGeneration++
        showOverlaySheet(
            source = source,
            rawText = rawText,
            amountCents = amountCents,
            initialType = type,
            suggestedCategory = suggestedCategory,
            autoRunLocalAi = autoRunLocalAi,
            pendingAiRequestId = pendingAiRequestId,
            myGen = overlayGeneration
        )
        return START_NOT_STICKY
    }

    private fun showOverlaySheet(
        source: String,
        rawText: String,
        amountCents: Long,
        initialType: RecordType,
        suggestedCategory: String,
        autoRunLocalAi: Boolean,
        pendingAiRequestId: Long,
        myGen: Int
    ) {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val repo = LedgerRepository(this)
        val allCategories = repo.queryCategoriesSync()
        var currentType = initialType
        var selectedCategory: CategoryEntity? = null
        var userPickedCategory = false
        var userToggledType = false
        var userEditedAmount = false
        var programmaticAmountSet = false
        var aiExtractedNote: String? = null

        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val isOpaque = AppPreferences(this).isOverlayOpaqueEnabled()

        // Default: crisp 100% opaque surface for high readability; optional frosted glass if user disables opaque mode
        val sheetBgColor = if (isOpaque) {
            if (isDark) Color.parseColor("#FF1C1F26") else Color.parseColor("#FFFFFFFF")
        } else {
            if (isDark) Color.parseColor("#CC181C24") else Color.parseColor("#DCF4F5F8")
        }
        val glassBorderColor = if (isDark) Color.parseColor("#2AFFFFFF") else Color.parseColor("#18000000")
        val primaryTextColor = if (isDark) Color.parseColor("#F5F7FA") else Color.parseColor("#181A1F")
        val secondaryTextColor = if (isDark) Color.parseColor("#A4ACB8") else Color.parseColor("#5C626B")
        val inputBgColor = if (isOpaque) {
            if (isDark) Color.parseColor("#FF282C36") else Color.parseColor("#FFF3F5F8")
        } else {
            if (isDark) Color.parseColor("#30FFFFFF") else Color.parseColor("#B3FFFFFF")
        }
        val chipUnselectedBg = if (isOpaque) {
            if (isDark) Color.parseColor("#FF282C36") else Color.parseColor("#FFF0F2F6")
        } else {
            if (isDark) Color.parseColor("#1FFFFFFF") else Color.parseColor("#88FFFFFF")
        }
        val handleColor = if (isDark) Color.parseColor("#44FFFFFF") else Color.parseColor("#2A000000")

        // Flush bottom-docked sheet: rounded top corners only (28dp), 0dp bottom corners.
        // Extends cleanly behind Xiaomi HyperOS gesture pill while keeping buttons above it.
        val navBarBottomPx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
        } else {
            val resId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
            if (resId > 0) resources.getDimensionPixelSize(resId) else dp(24)
        }
        val baseBottomPadding = dp(18)

        val r = dp(24).toFloat()
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), baseBottomPadding + navBarBottomPx)
            background = GradientDrawable().apply {
                setColor(sheetBgColor)
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setStroke(dp(1), glassBorderColor)
            }
            elevation = dp(18).toFloat()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setOnApplyWindowInsetsListener { v, insets ->
                    val navBottom = insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
                    val imeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom
                    val effectiveBottom = if (imeBottom > 0) baseBottomPadding else baseBottomPadding + navBottom
                    v.setPadding(dp(20), dp(12), dp(20), effectiveBottom)
                    insets
                }
            }
        }

        // Top drag handle pill
        val handle = View(this).apply {
            background = GradientDrawable().apply {
                setColor(handleColor)
                cornerRadius = dp(3).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(14)
            }
        }
        sheet.addView(handle)

        // Header row: source label + Expense/Income toggle pill
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleView = TextView(this).apply {
            text = "LspLedger · ${formatSourceLabel(source)}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(secondaryTextColor)
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val typeToggleBtn = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            paint.isFakeBoldText = true
            setPadding(dp(14), dp(7), dp(14), dp(7))
        }

        val hasLocalSlm = LocalSlmEngine.isSelectedBackendReady(this)
        var isAiRunning = false
        val localAiBtn = TextView(this).apply {
            text = "AI 识别"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            paint.isFakeBoldText = true
            setTextColor(Color.parseColor("#3D7EFF"))
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#183D7EFF"))
                setStroke(dp(1), Color.parseColor("#383D7EFF"))
                cornerRadius = dp(999).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                rightMargin = dp(8)
            }
            visibility = if (hasLocalSlm) View.VISIBLE else View.GONE
        }

        topBar.addView(titleView)
        topBar.addView(localAiBtn)
        topBar.addView(typeToggleBtn)
        sheet.addView(topBar)

        // Amount row: ¥ + big editable field
        val amountRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(8))
        }

        val currencyLabel = TextView(this).apply {
            text = "¥"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            paint.isFakeBoldText = true
            setPadding(0, 0, dp(8), 0)
        }

        val amountInput = EditText(this).apply {
            if (amountCents > 0L) {
                setText(formatCents(amountCents))
            } else {
                hint = "输入金额"
                setHintTextColor(secondaryTextColor)
            }
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            paint.isFakeBoldText = true
            minHeight = dp(50)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            background = GradientDrawable().apply {
                setColor(inputBgColor)
                cornerRadius = dp(12).toFloat()
            }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (!programmaticAmountSet) userEditedAmount = true
                }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
        }

        amountRow.addView(currencyLabel)
        amountRow.addView(amountInput)
        sheet.addView(amountRow)

        // Raw summary
        val summaryView = TextView(this).apply {
            text = rawText.replace("\n", " ").take(84)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(secondaryTextColor)
            setPadding(0, dp(4), 0, dp(14))
            maxLines = 2
        }
        sheet.addView(summaryView)

        // Category 4-column grid (shows all categories at once without horizontal scrolling)
        val gridContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(2), dp(2), dp(2), dp(6))
        }
        val gridScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipChildren = false
            clipToPadding = false
            addView(gridContainer)
        }
        sheet.addView(
            gridScroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        var confirmBtnRef: TextView? = null

        fun rebuildChipsAndTypeUi() {
            val isExpense = currentType == RecordType.EXPENSE
            val accentColor = if (isExpense) Color.parseColor("#E5484D") else Color.parseColor("#18A058")
            typeToggleBtn.text = if (isExpense) "支出 ⇄" else "收入 ⇄"
            typeToggleBtn.setTextColor(accentColor)
            typeToggleBtn.background = GradientDrawable().apply {
                setColor(if (isExpense) Color.parseColor("#1FE5484D") else Color.parseColor("#1F18A058"))
                setStroke(dp(1), if (isExpense) Color.parseColor("#44E5484D") else Color.parseColor("#4418A058"))
                cornerRadius = dp(999).toFloat()
            }
            currencyLabel.setTextColor(accentColor)
            amountInput.setTextColor(accentColor)
            confirmBtnRef?.let { btn ->
                btn.text = if (isExpense) "确认支出" else "确认收入"
                btn.background = GradientDrawable().apply {
                    setColor(accentColor)
                    cornerRadius = dp(999).toFloat()
                }
            }

            val filtered = allCategories.filter { it.type == currentType }
            if (selectedCategory == null || selectedCategory?.type != currentType) {
                selectedCategory = filtered.firstOrNull { it.name == suggestedCategory } ?: filtered.firstOrNull()
            }

            gridContainer.removeAllViews()
            val columns = 4
            val rows = filtered.chunked(columns)
            rows.forEachIndexed { rowIdx, rowCats ->
                val rowLayout = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    clipChildren = false
                    clipToPadding = false
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (rowIdx > 0) topMargin = dp(8)
                    }
                }

                for (colIdx in 0 until columns) {
                    val cat = rowCats.getOrNull(colIdx)
                    if (cat == null) {
                        val spacer = View(this).apply {
                            layoutParams = LinearLayout.LayoutParams(0, dp(1), 1f).apply {
                                if (colIdx < columns - 1) rightMargin = dp(8)
                            }
                        }
                        rowLayout.addView(spacer)
                        continue
                    }

                    val isSelected = cat.id == selectedCategory?.id
                    val catColor = runCatching { Color.parseColor(cat.colorHex) }.getOrDefault(Color.parseColor("#4D96FF"))

                    val cellBgColor = if (isSelected) {
                        Color.argb(if (isDark) 58 else 36, Color.red(catColor), Color.green(catColor), Color.blue(catColor))
                    } else {
                        chipUnselectedBg
                    }
                    val cellStrokeColor = if (isSelected) {
                        Color.argb(if (isDark) 130 else 96, Color.red(catColor), Color.green(catColor), Color.blue(catColor))
                    } else {
                        glassBorderColor
                    }

                    val cell = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        setPadding(dp(4), dp(10), dp(4), dp(10))
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (colIdx < columns - 1) rightMargin = dp(8)
                        }
                        background = GradientDrawable().apply {
                            setColor(cellBgColor)
                            cornerRadius = dp(16).toFloat()
                            setStroke(if (isSelected) dp(2) else dp(1), cellStrokeColor)
                        }
                        setOnClickListener { v ->
                            v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                            userPickedCategory = true
                            selectedCategory = cat
                            rebuildChipsAndTypeUi()
                        }
                    }

                    val iconView = ImageView(this).apply {
                        setImageDrawable(
                            OverlayVectorIcon(
                                iconKey = cat.iconKey,
                                tintColor = catColor,
                                sizePx = dp(20)
                            )
                        )
                        layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                            bottomMargin = dp(4)
                        }
                    }

                    val labelView = TextView(this).apply {
                        text = cat.name
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        paint.isFakeBoldText = isSelected
                        setTextColor(if (isSelected) catColor else primaryTextColor)
                        maxLines = 1
                        gravity = Gravity.CENTER
                    }

                    cell.addView(iconView)
                    cell.addView(labelView)
                    rowLayout.addView(cell)
                }

                gridContainer.addView(rowLayout)
            }
        }

        typeToggleBtn.setOnClickListener {
            userToggledType = true
            currentType = if (currentType == RecordType.EXPENSE) RecordType.INCOME else RecordType.EXPENSE
            rebuildChipsAndTypeUi()
        }

        fun applyAiResultOnMain(slm: LocalSlmResult, isAuto: Boolean) {
            if (myGen != overlayGeneration || isDismissing || overlayView == null) return
            isAiRunning = false
            localAiBtn.alpha = 1f
            if (slm.ok) {
                val appliedType = if (!isAuto || !userToggledType) slm.recordType else currentType
                currentType = appliedType
                if (!isAuto || !userPickedCategory) {
                    val matchedCat = allCategories.firstOrNull {
                        it.type == currentType && it.name == slm.category
                    }
                    if (matchedCat != null) {
                        selectedCategory = matchedCat
                    }
                }
                if (slm.amountCents != null && slm.amountCents > 0L && (!isAuto || !userEditedAmount)) {
                    programmaticAmountSet = true
                    amountInput.setText(formatCents(slm.amountCents))
                    programmaticAmountSet = false
                }
                if (slm.note.isNotBlank()) {
                    aiExtractedNote = slm.note
                    summaryView.text = slm.note
                }
                localAiBtn.text = if (isAuto) "AI 已识别" else "AI 识别"
                rebuildChipsAndTypeUi()
                if (!isAuto) {
                    Toast.makeText(
                        this@FloatingConfirmService,
                        "已识别：${slm.recordType.label}「${slm.category}」",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } else {
                localAiBtn.text = "AI 识别"
                if (!isAuto) {
                    Toast.makeText(
                        this@FloatingConfirmService,
                        "本地 AI 识别失败：${slm.error}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        fun runLocalAiAsync(isAuto: Boolean) {
            if (isAiRunning || isDismissing || !hasLocalSlm) return
            isAiRunning = true
            localAiBtn.text = if (isAuto) "AI 分类中..." else "识别中..."
            localAiBtn.alpha = 0.65f
            val habitPrompt = AppPreferences(this).aiConfig.value.customHabitPrompt
            slmExecutor.execute {
                val slm = LocalSlmEngine.parseBillWithSelectedBackend(
                    context = this@FloatingConfirmService,
                    source = source,
                    rawText = rawText,
                    categories = allCategories,
                    customHabitPrompt = habitPrompt
                )
                mainHandler.post { applyAiResultOnMain(slm, isAuto) }
            }
        }

        localAiBtn.setOnClickListener {
            runLocalAiAsync(isAuto = false)
        }
        rebuildChipsAndTypeUi()

        if (pendingAiRequestId > 0L) {
            isAiRunning = true
            localAiBtn.visibility = View.VISIBLE
            localAiBtn.text = "AI 分类中..."
            localAiBtn.alpha = 0.65f
            PendingAiTracker.attach(pendingAiRequestId) { slm ->
                mainHandler.post { applyAiResultOnMain(slm, isAuto = true) }
            }
        } else if (autoRunLocalAi && hasLocalSlm) {
            runLocalAiAsync(isAuto = true)
        }

        // Full-width large action buttons
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(16), 0, 0)
        }

        val ignoreBtn = TextView(this).apply {
            text = "忽略"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            paint.isFakeBoldText = true
            setTextColor(primaryTextColor)
            background = GradientDrawable().apply {
                setColor(chipUnselectedBg)
                cornerRadius = dp(999).toFloat()
                setStroke(dp(1), glassBorderColor)
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(50), 1f).apply {
                rightMargin = dp(10)
            }
            setOnClickListener {
                dismissOverlayWithAnimation()
            }
        }

        val confirmBtn = TextView(this).apply {
            text = if (currentType == RecordType.EXPENSE) "确认支出" else "确认收入"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(Color.WHITE)
            paint.isFakeBoldText = true
            background = GradientDrawable().apply {
                setColor(
                    if (currentType == RecordType.EXPENSE) Color.parseColor("#E5484D")
                    else Color.parseColor("#18A058")
                )
                cornerRadius = dp(999).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(50), 1.4f)
            setOnClickListener {
                if (isDismissing) return@setOnClickListener
                val editedYuan = amountInput.text?.toString()?.trim()?.toDoubleOrNull()
                if (editedYuan == null || editedYuan <= 0.0) {
                    Toast.makeText(this@FloatingConfirmService, "请输入大于 0 的金额", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val finalCents = (editedYuan * 100.0).roundToLong()
                val cat = selectedCategory
                val chosenName = cat?.name ?: suggestedCategory
                val catId = cat?.id ?: repo.findCategoryIdByNameSync(suggestedCategory, currentType)
                val finalNote = aiExtractedNote?.takeIf { it.isNotBlank() }
                    ?: rawText.substringBefore(" · [").replace(Regex("\\[WCDB [^\\]]+\\]\\s*"), "").replace("\n", " ").trim().take(48)
                val txId = repo.addTransactionSync(
                    type = currentType,
                    amountCents = finalCents,
                    categoryId = catId,
                    tags = listOf(formatSourceLabel(source)),
                    note = finalNote,
                    source = source
                )
                if (chosenName != suggestedCategory || currentType != initialType) {
                    repo.recordCorrectionSync(
                        transactionId = txId,
                        rawText = rawText,
                        oldCategory = suggestedCategory,
                        newCategory = chosenName
                    )
                }
                // Online self-training: immediately update local BGE classification head in background
                BgeOnlineClassifier.learnAsync(
                    context = this@FloatingConfirmService,
                    rawText = rawText,
                    targetCategory = chosenName,
                    recordType = currentType,
                    previousWrongCategory = if (chosenName != suggestedCategory) suggestedCategory else null
                )
                val prefix = if (currentType == RecordType.EXPENSE) "-" else "+"
                Toast.makeText(
                    this@FloatingConfirmService,
                    "已入账：$chosenName $prefix¥${formatCents(finalCents)}",
                    Toast.LENGTH_SHORT
                ).show()
                dismissOverlayWithAnimation()
            }
        }

        confirmBtnRef = confirmBtn
        actions.addView(ignoreBtn)
        actions.addView(confirmBtn)
        sheet.addView(actions)

        var windowFlags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (!isOpaque && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            windowFlags = windowFlags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            windowFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // Draw flush behind the gesture navigation bar; only inset for the soft keyboard
                fitInsetsTypes = WindowInsets.Type.ime()
            }
            if (!isOpaque && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                blurBehindRadius = 56
            }
            @Suppress("DEPRECATION")
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        try {
            sheet.alpha = 0f
            sheet.translationY = dp(260).toFloat()
            wm.addView(sheet, params)
            overlayView = sheet
            sheet.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(280L)
                .setInterpolator(hyperOsEaseOut)
                .start()
        } catch (_: Throwable) {
            stopSelf()
        }
    }

    private fun dismissOverlayWithAnimation() {
        val view = overlayView ?: run {
            stopSelf()
            return
        }
        if (isDismissing) return
        isDismissing = true
        view.animate().cancel()
        view.animate()
            .alpha(0f)
            .translationY(dp(240).toFloat())
            .setDuration(200L)
            .setInterpolator(hyperOsEaseIn)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    removeCurrentOverlayImmediate()
                    stopSelf()
                }

                override fun onAnimationCancel(animation: Animator) {
                    removeCurrentOverlayImmediate()
                    stopSelf()
                }
            })
            .start()
    }

    private fun removeCurrentOverlayImmediate() {
        val view = overlayView ?: return
        view.animate().cancel()
        try {
            windowManager?.removeView(view)
        } catch (_: Throwable) {
            // ignore
        }
        overlayView = null
    }

    override fun onDestroy() {
        removeCurrentOverlayImmediate()
        super.onDestroy()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    private fun formatSourceLabel(source: String): String = when {
        source.startsWith("WECHAT") -> "微信"
        source.startsWith("ALIPAY") -> "支付宝"
        source.startsWith("UNIONPAY") -> "云闪付"
        source == "SANDBOX" -> "模拟测试"
        else -> source
    }

    companion object {
        const val ACTION_AI_KEEPALIVE = "com.lspledger.app.action.AI_KEEPALIVE"
        const val ACTION_AI_RELEASE = "com.lspledger.app.action.AI_RELEASE"
        const val EXTRA_SOURCE = "source"
        const val EXTRA_RAW_TEXT = "raw_text"
        const val EXTRA_AMOUNT_CENTS = "amount_cents"
        const val EXTRA_TYPE = "type"
        const val EXTRA_CATEGORY = "category"
        const val EXTRA_AUTO_RUN_AI = "auto_run_ai"
        const val EXTRA_PENDING_AI_REQ_ID = "pending_ai_req_id"

        fun acquireAiKeepAlive(context: Context) {
            runCatching {
                context.startService(Intent(context, FloatingConfirmService::class.java).setAction(ACTION_AI_KEEPALIVE))
            }
        }

        fun releaseAiKeepAlive(context: Context) {
            runCatching {
                context.startService(Intent(context, FloatingConfirmService::class.java).setAction(ACTION_AI_RELEASE))
            }
        }

        fun show(
            context: Context,
            source: String,
            rawText: String,
            amountCents: Long,
            type: RecordType,
            suggestedCategory: String,
            autoRunLocalAi: Boolean = false,
            pendingAiRequestId: Long = -1L
        ) {
            val intent = Intent(context, FloatingConfirmService::class.java).apply {
                putExtra(EXTRA_SOURCE, source)
                putExtra(EXTRA_RAW_TEXT, rawText)
                putExtra(EXTRA_AMOUNT_CENTS, amountCents)
                putExtra(EXTRA_TYPE, type.dbValue)
                putExtra(EXTRA_CATEGORY, suggestedCategory)
                putExtra(EXTRA_AUTO_RUN_AI, autoRunLocalAi)
                putExtra(EXTRA_PENDING_AI_REQ_ID, pendingAiRequestId)
            }
            try {
                context.startService(intent)
            } catch (t: Throwable) {
                android.util.Log.w("LspLedgerOverlay", "startService failed in background: ${t.message}")
            }
        }
    }
}
