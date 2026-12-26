package com.lspledger.app.overlay

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.lspledger.app.data.CategoryEntity
import com.lspledger.app.data.LedgerRepository
import com.lspledger.app.data.RecordType
import com.lspledger.app.data.formatCents
import kotlin.math.roundToLong

/**
 * Large, thumb-friendly HyperOS-styled bottom floating confirmation sheet.
 * Supports editing the recognized amount, toggling Expense/Income, switching categories,
 * and big full-width Ignore / Confirm buttons.
 */
class FloatingConfirmService : Service() {

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var isDismissing: Boolean = false
    private val hyperOsOutInterpolator = PathInterpolator(0.2f, 0.9f, 0.2f, 1.0f)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || !Settings.canDrawOverlays(this)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val source = intent.getStringExtra(EXTRA_SOURCE) ?: "AUTO"
        val rawText = intent.getStringExtra(EXTRA_RAW_TEXT) ?: ""
        val amountCents = intent.getLongExtra(EXTRA_AMOUNT_CENTS, 0L)
        val type = RecordType.fromDb(intent.getStringExtra(EXTRA_TYPE) ?: RecordType.EXPENSE.dbValue)
        val suggestedCategory = intent.getStringExtra(EXTRA_CATEGORY) ?: "其他支出"

        removeCurrentOverlay()
        showOverlayCard(source, rawText, amountCents, type, suggestedCategory)
        return START_NOT_STICKY
    }

    private fun showOverlayCard(
        source: String,
        rawText: String,
        amountCents: Long,
        initialType: RecordType,
        suggestedCategory: String
    ) {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val repo = LedgerRepository(this)
        val allCategories = repo.queryCategoriesSync()
        var currentType = initialType
        var selectedCategory: CategoryEntity? = null

        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val cardBgColor = if (isDark) Color.parseColor("#FA1E2024") else Color.parseColor("#FCFFFFFF")
        val borderColor = if (isDark) Color.parseColor("#2AFFFFFF") else Color.parseColor("#1A000000")
        val primaryTextColor = if (isDark) Color.parseColor("#F2F4F7") else Color.parseColor("#1D1E20")
        val secondaryTextColor = if (isDark) Color.parseColor("#9DA3AB") else Color.parseColor("#666A70")
        val inputBgColor = if (isDark) Color.parseColor("#2B2F37") else Color.parseColor("#F3F5F8")
        val chipUnselectedBg = if (isDark) Color.parseColor("#2B2F37") else Color.parseColor("#F0F2F5")

        // Outer wrapper gives clean horizontal margins while keeping the card wide
        val outerWrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(20))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = GradientDrawable().apply {
                setColor(cardBgColor)
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), borderColor)
            }
            elevation = dp(14).toFloat()
        }

        // Top row: source title + Expense/Income toggle button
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
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }

        topBar.addView(titleView)
        topBar.addView(typeToggleBtn)
        root.addView(topBar)

        // Amount row: big ¥ prefix + large editable EditText
        val amountRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(8))
        }

        val currencyLabel = TextView(this).apply {
            text = "¥"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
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
            minHeight = dp(48)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            background = GradientDrawable().apply {
                setColor(inputBgColor)
                cornerRadius = dp(14).toFloat()
            }
        }

        amountRow.addView(currencyLabel)
        amountRow.addView(amountInput)
        root.addView(amountRow)

        // Raw summary text
        val summaryView = TextView(this).apply {
            text = rawText.replace("\n", " ").take(80)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(primaryTextColor)
            setPadding(0, dp(4), 0, dp(14))
            maxLines = 2
        }
        root.addView(summaryView)

        // Category quick chips (larger touch targets)
        val chipScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(4))
        }
        chipScroll.addView(chipRow)
        root.addView(chipScroll)

        fun rebuildChipsAndTypeUi() {
            val isExpense = currentType == RecordType.EXPENSE
            val accentColor = if (isExpense) Color.parseColor("#FF5C5C") else Color.parseColor("#00C48C")
            typeToggleBtn.text = if (isExpense) "支出 ⇄" else "收入 ⇄"
            typeToggleBtn.setTextColor(accentColor)
            typeToggleBtn.background = GradientDrawable().apply {
                setColor(if (isExpense) Color.parseColor("#22E53935") else Color.parseColor("#2200A86B"))
                cornerRadius = dp(12).toFloat()
            }
            currencyLabel.setTextColor(accentColor)
            amountInput.setTextColor(accentColor)

            val filtered = allCategories.filter { it.type == currentType }
            if (selectedCategory == null || selectedCategory?.type != currentType) {
                selectedCategory = filtered.firstOrNull { it.name == suggestedCategory } ?: filtered.firstOrNull()
            }

            chipRow.removeAllViews()
            filtered.forEach { cat ->
                val isSelected = cat.id == selectedCategory?.id
                val tv = TextView(this).apply {
                    text = cat.name
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    paint.isFakeBoldText = isSelected
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(10) }
                    background = GradientDrawable().apply {
                        setColor(if (isSelected) Color.parseColor("#0D84FF") else chipUnselectedBg)
                        cornerRadius = dp(14).toFloat()
                    }
                    setTextColor(if (isSelected) Color.WHITE else primaryTextColor)
                    setOnClickListener {
                        selectedCategory = cat
                        rebuildChipsAndTypeUi()
                    }
                }
                chipRow.addView(tv)
            }
        }

        typeToggleBtn.setOnClickListener {
            currentType = if (currentType == RecordType.EXPENSE) RecordType.INCOME else RecordType.EXPENSE
            rebuildChipsAndTypeUi()
        }
        rebuildChipsAndTypeUi()

        // Full-width large bottom action buttons (Ignore + Confirm)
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
            minHeight = dp(48)
            background = GradientDrawable().apply {
                setColor(chipUnselectedBg)
                cornerRadius = dp(14).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                rightMargin = dp(10)
            }
            setOnClickListener {
                dismissOverlayWithAnimation()
            }
        }

        val confirmBtn = TextView(this).apply {
            text = "确认入账"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(Color.WHITE)
            paint.isFakeBoldText = true
            minHeight = dp(48)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0D84FF"))
                cornerRadius = dp(14).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1.4f)
            setOnClickListener {
                val editedYuan = amountInput.text?.toString()?.trim()?.toDoubleOrNull()
                if (editedYuan == null || editedYuan <= 0.0) {
                    Toast.makeText(this@FloatingConfirmService, "请输入大于 0 的金额", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val finalCents = (editedYuan * 100.0).roundToLong()
                val cat = selectedCategory
                val chosenName = cat?.name ?: suggestedCategory
                val catId = cat?.id ?: repo.findCategoryIdByNameSync(suggestedCategory, currentType)
                val txId = repo.addTransactionSync(
                    type = currentType,
                    amountCents = finalCents,
                    categoryId = catId,
                    tags = listOf(formatSourceLabel(source)),
                    note = rawText.replace("\n", " ").take(48),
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
                val prefix = if (currentType == RecordType.EXPENSE) "-" else "+"
                Toast.makeText(
                    this@FloatingConfirmService,
                    "已入账：$chosenName $prefix¥${formatCents(finalCents)}",
                    Toast.LENGTH_SHORT
                ).show()
                dismissOverlayWithAnimation()
            }
        }

        actions.addView(ignoreBtn)
        actions.addView(confirmBtn)
        root.addView(actions)
        outerWrapper.addView(root)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(12)
            @Suppress("DEPRECATION")
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        try {
            isDismissing = false
            outerWrapper.alpha = 0f
            outerWrapper.translationY = dp(80).toFloat()
            wm.addView(outerWrapper, params)
            overlayView = outerWrapper
            outerWrapper.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(280L)
                .setInterpolator(hyperOsOutInterpolator)
                .start()
        } catch (_: Throwable) {
            stopSelf()
        }
    }

    private fun dismissOverlayWithAnimation() {
        if (isDismissing) return
        val view = overlayView
        if (view == null) {
            stopSelf()
            return
        }
        isDismissing = true
        view.animate().cancel()
        view.animate()
            .alpha(0f)
            .translationY(dp(80).toFloat())
            .setDuration(200L)
            .setInterpolator(hyperOsOutInterpolator)
            .withEndAction {
                removeCurrentOverlay()
                stopSelf()
            }
            .start()
    }

    private fun removeCurrentOverlay() {
        val view = overlayView ?: return
        view.animate().cancel()
        try {
            windowManager?.removeView(view)
        } catch (_: Throwable) {
            // ignore
        }
        overlayView = null
        isDismissing = false
    }

    override fun onDestroy() {
        removeCurrentOverlay()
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
        const val EXTRA_SOURCE = "source"
        const val EXTRA_RAW_TEXT = "raw_text"
        const val EXTRA_AMOUNT_CENTS = "amount_cents"
        const val EXTRA_TYPE = "type"
        const val EXTRA_CATEGORY = "category"

        fun show(
            context: Context,
            source: String,
            rawText: String,
            amountCents: Long,
            type: RecordType,
            suggestedCategory: String
        ) {
            val intent = Intent(context, FloatingConfirmService::class.java).apply {
                putExtra(EXTRA_SOURCE, source)
                putExtra(EXTRA_RAW_TEXT, rawText)
                putExtra(EXTRA_AMOUNT_CENTS, amountCents)
                putExtra(EXTRA_TYPE, type.dbValue)
                putExtra(EXTRA_CATEGORY, suggestedCategory)
            }
            context.startService(intent)
        }
    }
}
