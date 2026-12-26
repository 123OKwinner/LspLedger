package com.lspledger.app.overlay

import android.app.Service
import android.content.Context
import android.content.Intent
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
 * HyperOS-styled bottom floating confirmation card.
 * Allows editing the recognized amount, toggling Expense/Income, and switching category before saving.
 */
class FloatingConfirmService : Service() {

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null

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

        val isDark = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val cardBgColor = if (isDark) Color.parseColor("#F51E2024") else Color.parseColor("#FAFFFFFF")
        val borderColor = if (isDark) Color.parseColor("#24FFFFFF") else Color.parseColor("#18000000")
        val primaryTextColor = if (isDark) Color.parseColor("#F0F2F5") else Color.parseColor("#222222")
        val secondaryTextColor = if (isDark) Color.parseColor("#9BA1A8") else Color.parseColor("#666666")
        val inputBgColor = if (isDark) Color.parseColor("#2A2D34") else Color.parseColor("#F4F6F9")
        val chipUnselectedBg = if (isDark) Color.parseColor("#2A2D34") else Color.parseColor("#F0F2F5")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                setColor(cardBgColor)
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), borderColor)
            }
            elevation = dp(10).toFloat()
        }

        // Header row: source + type toggle pill + editable amount
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleView = TextView(this).apply {
            text = "LspLedger · ${formatSourceLabel(source)}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(secondaryTextColor)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val typeToggleBtn = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(8) }
        }

        val amountInput = EditText(this).apply {
            if (amountCents > 0L) {
                setText(formatCents(amountCents))
            } else {
                hint = "输入金额"
                setHintTextColor(secondaryTextColor)
            }
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            paint.isFakeBoldText = true
            gravity = Gravity.END
            minWidth = dp(84)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = GradientDrawable().apply {
                setColor(inputBgColor)
                cornerRadius = dp(10).toFloat()
            }
        }

        header.addView(titleView)
        header.addView(typeToggleBtn)
        header.addView(amountInput)
        root.addView(header)

        // Raw summary text
        val summaryView = TextView(this).apply {
            text = rawText.take(64)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(primaryTextColor)
            setPadding(0, dp(6), 0, dp(10))
            maxLines = 2
        }
        root.addView(summaryView)

        // Category quick chips
        val chipScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        chipScroll.addView(chipRow)
        root.addView(chipScroll)

        fun rebuildChipsAndTypeUi() {
            val isExpense = currentType == RecordType.EXPENSE
            typeToggleBtn.text = if (isExpense) "支出 ⇄" else "收入 ⇄"
            typeToggleBtn.setTextColor(if (isExpense) Color.parseColor("#FF5C5C") else Color.parseColor("#00C48C"))
            typeToggleBtn.background = GradientDrawable().apply {
                setColor(if (isExpense) Color.parseColor("#22E53935") else Color.parseColor("#2200A86B"))
                cornerRadius = dp(10).toFloat()
            }
            amountInput.setTextColor(if (isExpense) Color.parseColor("#FF5C5C") else Color.parseColor("#00C48C"))

            val filtered = allCategories.filter { it.type == currentType }
            if (selectedCategory == null || selectedCategory?.type != currentType) {
                selectedCategory = filtered.firstOrNull { it.name == suggestedCategory } ?: filtered.firstOrNull()
            }

            chipRow.removeAllViews()
            filtered.forEach { cat ->
                val isSelected = cat.id == selectedCategory?.id
                val tv = TextView(this).apply {
                    text = cat.name
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(8) }
                    background = GradientDrawable().apply {
                        setColor(if (isSelected) Color.parseColor("#0D84FF") else chipUnselectedBg)
                        cornerRadius = dp(12).toFloat()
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

        // Action buttons
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(12), 0, 0)
        }

        val ignoreBtn = TextView(this).apply {
            text = "忽略"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Color.parseColor("#666666"))
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setOnClickListener {
                removeCurrentOverlay()
                stopSelf()
            }
        }

        val confirmBtn = TextView(this).apply {
            text = "确认入账"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Color.WHITE)
            paint.isFakeBoldText = true
            setPadding(dp(18), dp(8), dp(18), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0D84FF"))
                cornerRadius = dp(12).toFloat()
            }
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
                    note = rawText.take(48),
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
                removeCurrentOverlay()
                stopSelf()
            }
        }

        actions.addView(ignoreBtn)
        actions.addView(confirmBtn)
        root.addView(actions)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(32)
            horizontalMargin = 0.04f
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        try {
            root.alpha = 0f
            root.translationY = dp(48).toFloat()
            wm.addView(root, params)
            overlayView = root
            root.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(220L)
                .start()
        } catch (_: Throwable) {
            stopSelf()
        }
    }

    private fun removeCurrentOverlay() {
        val view = overlayView ?: return
        try {
            windowManager?.removeView(view)
        } catch (_: Throwable) {
            // ignore
        }
        overlayView = null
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

    private fun formatSourceLabel(source: String): String = when (source) {
        "WECHAT" -> "微信"
        "ALIPAY" -> "支付宝"
        "UNIONPAY" -> "云闪付"
        "SANDBOX" -> "模拟测试"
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
