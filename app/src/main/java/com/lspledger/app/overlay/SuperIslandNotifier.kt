package com.lspledger.app.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Log
import com.lspledger.app.MainActivity
import com.lspledger.app.R
import com.lspledger.app.data.RecordType
import com.lspledger.app.data.formatCents

enum class AutoRecordFeedbackMode(val label: String) {
    LIVE_UPDATE_ISLAND("系统灵动岛 / 超级岛"),
    TOAST_FALLBACK("普通 Toast 提示")
}

/**
 * Displays auto-recorded expense/income feedback on Xiaomi HyperOS Super Island
 * (Android 16+ Live Updates Promoted Ongoing + Xiaomi Focus Notification JSON),
 * and gracefully falls back to Toast on unsupported devices or when permission is off.
 */
object SuperIslandNotifier {
    private const val TAG = "LspLedgerIsland"
    private const val CHANNEL_ID = "auto_record_island_v2"
    private const val NOTIFICATION_ID = 20261
    private const val AUTO_DISMISS_MS = 6_000L

    fun detectSupport(context: Context): AutoRecordFeedbackMode {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return AutoRecordFeedbackMode.TOAST_FALLBACK
        if (!nm.areNotificationsEnabled()) {
            return AutoRecordFeedbackMode.TOAST_FALLBACK
        }
        // Use the official Android 16+ Live Updates (Promoted Ongoing Notifications) API.
        // HyperOS 3/4 bridges Android 16+ Live Updates directly onto the Super Island without
        // requiring Xiaomi GetApps cloud-signed miui.focus.param whitelisting.
        if (Build.VERSION.SDK_INT >= 36 && canPostPromotedSafe(nm)) {
            return AutoRecordFeedbackMode.LIVE_UPDATE_ISLAND
        }
        return AutoRecordFeedbackMode.TOAST_FALLBACK
    }

    /**
     * Attempts to post an Android 16+ Live Update (Promoted Ongoing) notification for an auto-recorded bill.
     * Returns true if posted to the system island/live-update chip; returns false if unsupported/unpermitted
     * so the caller falls back to showing a standard Toast.
     */
    fun notifyAutoRecorded(
        context: Context,
        type: RecordType,
        category: String,
        amountCents: Long,
        note: String = ""
    ): Boolean {
        val mode = detectSupport(context)
        if (mode == AutoRecordFeedbackMode.TOAST_FALLBACK) {
            return false
        }

        return runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            ensureChannel(nm)

            val amountStr = formatCents(amountCents)
            val sign = if (type == RecordType.EXPENSE) "-" else "+"
            val signedAmount = "$sign¥$amountStr"
            val compactAmt = if (amountStr.endsWith(".00")) {
                "$sign¥${amountStr.removeSuffix(".00")}"
            } else {
                signedAmount
            }
            // HyperOS 4 Live Updates bridge maps:
            //   Camera LEFT  <- smallIcon (we render crisp 2-char category text as Icon!)
            //   Camera RIGHT <- shortCriticalText (pure signed amount, e.g. "-¥18.50")
            val shortCritical = if (compactAmt.length <= 8) compactAmt else "¥$amountStr".take(8)
            val leftCategoryIcon = createCategoryTextIcon(category, type)

            val cleanNote = note.trim().take(12)
            val title = "已自动记账 · ${type.label}"
            val content = buildString {
                append(category)
                append(" · ")
                append(signedAmount)
                if (cleanNote.isNotEmpty() && cleanNote != category) {
                    append(" · ")
                    append(cleanNote)
                }
            }

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                NOTIFICATION_ID,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val accentColor = if (type == RecordType.EXPENSE) 0xFFE53935.toInt() else 0xFF00B894.toInt()
            val builder = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(leftCategoryIcon)
                .setColor(accentColor)
                .setContentTitle(title)
                .setContentText(content)
                .setStyle(Notification.BigTextStyle().bigText(content))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(true)
                .setTimeoutAfter(AUTO_DISMISS_MS)
                .setContentIntent(pendingIntent)

            if (Build.VERSION.SDK_INT >= 36) {
                builder.setRequestPromotedOngoing(true)
                builder.setShortCriticalText(shortCritical)
            }

            nm.notify(NOTIFICATION_ID, builder.build())
            Log.i(TAG, "Posted auto-record Live Update island ($mode): $category $signedAmount")
            true
        }.onFailure { t ->
            Log.w(TAG, "Failed to post island notification, falling back to Toast: ${t.message}")
        }.getOrDefault(false)
    }

    private fun ensureChannel(nm: NotificationManager) {
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "自动记账灵动岛提示",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "全自动记账时在系统灵动岛/实况通知胶囊中短暂显示入账结果"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun canPostPromotedSafe(nm: NotificationManager): Boolean {
        return if (Build.VERSION.SDK_INT >= 36) {
            runCatching { nm.canPostPromotedNotifications() }.getOrDefault(false)
        } else {
            false
        }
    }

    /**
     * Renders a single crisp medium-weight CJK category character (e.g. "餐", "行", "购", "红", "转")
     * inside a square 96x96 Icon. Because HyperOS 4's Live Update left slot is a fixed ~20dp square,
     * a single character at ~74px matches the exact visual height and MiSans Medium stroke weight
     * of the right-side amount text ("-¥18.50").
     */
    private fun createCategoryTextIcon(category: String, type: RecordType): Icon {
        val clean = category.trim()
        val label = when {
            clean.contains("餐饮") || clean.contains("吃") || clean.contains("饭") -> "餐"
            clean.contains("交通") || clean.contains("出行") -> "行"
            clean.contains("购物") -> "购"
            clean.contains("娱乐") || clean.contains("休闲") -> "娱"
            clean.contains("居住") || clean.contains("房租") -> "住"
            clean.contains("生活缴费") || clean.contains("水电") -> "缴"
            clean.contains("医疗") || clean.contains("健康") -> "医"
            clean.contains("学习") || clean.contains("教育") -> "学"
            clean.contains("红包") -> "红"
            clean.contains("转账") -> "转"
            clean.contains("退款") -> "退"
            clean.contains("工资") -> "薪"
            clean.contains("理财") -> "理"
            clean == "其他" || clean == "其他支出" -> "支"
            clean == "其他收入" -> "收"
            clean.isNotEmpty() -> clean.take(1)
            else -> if (type == RecordType.EXPENSE) "支" else "收"
        }
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textSize = 72f
        }
        val fm = paint.fontMetrics
        val baseline = (size / 2f) - (fm.ascent + fm.descent) / 2f
        canvas.drawText(label, size / 2f, baseline, paint)
        return Icon.createWithBitmap(bmp)
    }
}
