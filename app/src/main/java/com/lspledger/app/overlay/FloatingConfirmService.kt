package com.lspledger.app.overlay

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.lspledger.app.data.CategoryEntity
import com.lspledger.app.data.LedgerRepository
import com.lspledger.app.data.RecordType
import com.lspledger.app.data.formatCents

/**
 * HyperOS-styled lightweight floating overlay card for quick bill confirmation.
 * Triggered when a captured Hook bill has low confidence or silent mode is disabled.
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

        if (amountCents <= 0L) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        removeCurrentOverlay()
        showOverlayCard(source, rawText, amountCents, type, suggestedCategory)
        return START_NOT_STICKY
    }

    private fun showOverlayCard(
        source: String,
        rawText: String,
        amountCents: Long,
        type: RecordType,
        suggestedCategory: String
    ) {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val repo = LedgerRepository(this)
        val categories = repo.queryCategoriesSync().filter { it.type == type }
        var selectedCategory: CategoryEntity? =
            categories.firstOrNull { it.name == suggestedCategory } ?: categories.firstOrNull()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FAFFFFFF"))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#18000000"))
            }
            elevation = dp(10).toFloat()
        }

        // Header row: source + amount
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleView = TextView(this).apply {
            text = "LspLedger · ${formatSourceLabel(source)}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.parseColor("#666666"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val amountPrefix = if (type == RecordType.EXPENSE) "-" else "+"
        val amountView = TextView(this).apply {
            text = "$amountPrefix¥${formatCents(amountCents)}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(
                if (type == RecordType.EXPENSE) Color.parseColor("#E53935")
                else Color.parseColor("#00A86B")
            )
            paint.isFakeBoldText = true
        }

        header.addView(titleView)
        header.addView(amountView)
        root.addView(header)

        // Raw summary text
        val summaryView = TextView(this).apply {
            text = rawText.take(60)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.parseColor("#222222"))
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
        val chipViews = mutableListOf<Pair<CategoryEntity, TextView>>()

        fun refreshChips() {
            chipViews.forEach { (cat, tv) ->
                val isSelected = cat.id == selectedCategory?.id
                tv.background = GradientDrawable().apply {
                    setColor(if (isSelected) Color.parseColor("#0D84FF") else Color.parseColor("#F0F2F5"))
                    cornerRadius = dp(12).toFloat()
                }
                tv.setTextColor(if (isSelected) Color.WHITE else Color.parseColor("#333333"))
            }
        }

        categories.forEach { cat ->
            val tv = TextView(this).apply {
                text = cat.name
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(8) }
                setOnClickListener {
                    selectedCategory = cat
                    refreshChips()
                }
            }
            chipViews.add(cat to tv)
            chipRow.addView(tv)
        }
        refreshChips()
        chipScroll.addView(chipRow)
        root.addView(chipScroll)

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
                val cat = selectedCategory
                val chosenName = cat?.name ?: suggestedCategory
                val catId = cat?.id ?: repo.findCategoryIdByNameSync(suggestedCategory, type)
                val txId = repo.addTransactionSync(
                    type = type,
                    amountCents = amountCents,
                    categoryId = catId,
                    tags = listOf(formatSourceLabel(source)),
                    note = rawText.take(48),
                    source = source
                )
                if (chosenName != suggestedCategory) {
                    repo.recordCorrectionSync(
                        transactionId = txId,
                        rawText = rawText,
                        oldCategory = suggestedCategory,
                        newCategory = chosenName
                    )
                }
                Toast.makeText(
                    this@FloatingConfirmService,
                    "已入账：$chosenName $amountPrefix¥${formatCents(amountCents)}",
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
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(32)
            horizontalMargin = 0.04f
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
