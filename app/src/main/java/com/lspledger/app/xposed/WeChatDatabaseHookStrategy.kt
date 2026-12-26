package com.lspledger.app.xposed

import android.app.Application
import android.content.ContentValues
import android.net.Uri
import android.os.Bundle
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.util.concurrent.Executors

/**
 * WeChat core payment & bill hook strategy (inspired by AutoAccounting DatabaseHooker).
 *
 * Hooks WeChat's WCDB `SQLiteDatabase.insertWithOnConflict` on `message` and `AppMessage` tables:
 * - message.type == 318767153: WeChat Pay service notifications (exact amount, merchant, card)
 * - message.type == 419430449: Personal transfers (`<feedesc>`, `<paysubtype>`, `isSend`)
 * - message.type == 436207665: Red packets (`<sendertitle>`, `<feedesc>`, `isSend`)
 * - message.type == 10000: Group collections / system payment notices
 * - AppMessage.type == 2000: Transfer AppMessage XML
 */
class WeChatDatabaseHookStrategy(
    private val module: XposedModule,
    private val classLoader: ClassLoader
) {
    private val executor = Executors.newSingleThreadExecutor()

    fun install(): Boolean {
        var hookedCount = 0
        for (className in WCDB_CANDIDATE_CLASSES) {
            val clazz = runCatching { classLoader.loadClass(className) }.getOrNull() ?: continue
            val method = runCatching {
                clazz.getDeclaredMethod(
                    "insertWithOnConflict",
                    String::class.java,
                    String::class.java,
                    ContentValues::class.java,
                    Int::class.javaPrimitiveType
                )
            }.getOrNull() ?: continue

            method.isAccessible = true
            module.hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                .intercept { chain ->
                    val result = chain.proceed()
                    try {
                        val table = chain.args.getOrNull(0) as? String
                        val values = chain.args.getOrNull(2) as? ContentValues
                        if (table != null && values != null) {
                            handleInsert(table, values)
                        }
                    } catch (t: Throwable) {
                        module.log(Log.WARN, TAG, "event=wechat_db_inspect_error", t)
                    }
                    result
                }

            hookedCount++
            module.log(Log.INFO, TAG, "event=wechat_wcdb_hooked class=$className")
        }
        return hookedCount > 0
    }

    private fun handleInsert(table: String, values: ContentValues) {
        if (table != TABLE_MESSAGE && table != TABLE_APP_MESSAGE) return
        val type = values.getAsInteger("type") ?: return

        if (table == TABLE_MESSAGE && type in WATCHED_MSG_TYPES) {
            val isSend = values.getAsInteger("isSend")
            module.log(Log.INFO, TAG, "event=wechat_db_seen table=$table type=$type isSend=$isSend")
        } else if (table == TABLE_APP_MESSAGE) {
            module.log(Log.INFO, TAG, "event=wechat_db_seen table=$table type=$type")
        }

        val formattedEvent: String? = when (table) {
            TABLE_MESSAGE -> when (type) {
                TYPE_MSG_BOX -> parsePayMsgBox(values)
                TYPE_TRANSFER -> parseTransfer(values)
                TYPE_RED_PACKAGE -> parseRedPackage(values)
                TYPE_GROUP_SYSTEM -> parseGroupSystem(values)
                else -> null
            }
            TABLE_APP_MESSAGE -> if (type == APPMSG_TYPE_TRANSFER) {
                parseAppMsgTransfer(values)
            } else {
                null
            }
            else -> null
        }

        if (!formattedEvent.isNullOrBlank()) {
            dispatchToIngest(formattedEvent)
        }
    }

    /** WeChat Pay official receipt / payment notice (type=318767153) */
    private fun parsePayMsgBox(values: ContentValues): String? {
        val xml = values.getAsString("content") ?: return null
        val title = extractXmlTag(xml, "title").orEmpty()
        val des = extractXmlTag(xml, "des").orEmpty()
        val displayName = extractXmlTag(xml, "display_name").orEmpty()

        val combined = listOf(displayName, title, des)
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" | ")

        if (combined.isEmpty()) return null
        val isBill = PAY_BOX_KEYWORDS.any { combined.contains(it) }
        return if (isBill) sanitizeDigits(combined) else null
    }

    /** Personal WeChat transfer (type=419430449) */
    private fun parseTransfer(values: ContentValues): String? {
        val xml = values.getAsString("content") ?: return null
        val isSend = values.getAsInteger("isSend") ?: 0
        val feeDesc = extractXmlTag(xml, "feedesc").orEmpty()
        val paySubType = extractXmlTag(xml, "paysubtype")?.toIntOrNull() ?: 1
        val memo = extractXmlTag(xml, "pay_memo").orEmpty()

        if (feeDesc.isEmpty()) return null

        // paysubtype: 1=initiated, 3=received/accepted, 4=refunded
        module.log(Log.INFO, TAG, "event=wechat_transfer_xml isSend=$isSend paySubType=$paySubType feeDesc=$feeDesc")
        val directionLabel = when {
            paySubType == 4 -> "微信转账退还到账"
            paySubType == 3 -> "微信转账已收款到账"
            isSend == 1 -> "微信转账支付"
            else -> "微信转账待收款"
        }

        // Only skip passive unaccepted incoming transfer
        if (directionLabel == "微信转账待收款") {
            return null
        }

        val summary = buildString {
            append(directionLabel)
            append(" | 金额 ")
            append(feeDesc)
            if (memo.isNotEmpty()) {
                append(" | 备注 ")
                append(memo)
            }
        }
        return sanitizeDigits(summary)
    }

    /** WeChat Red Packet (type=436207665) */
    private fun parseRedPackage(values: ContentValues): String? {
        val xml = values.getAsString("content") ?: return null
        val isSend = values.getAsInteger("isSend") ?: 0
        val senderTitle = extractXmlTag(xml, "sendertitle").orEmpty()
        val feeDesc = extractXmlTag(xml, "feedesc").orEmpty()

        // Only record outgoing red packets if amount is present, or capture as event for confirmation
        val label = if (isSend == 1) "微信发红包支付" else "微信收到红包"
        if (feeDesc.isEmpty() && isSend != 1) return null

        val summary = buildString {
            append(label)
            if (feeDesc.isNotEmpty()) {
                append(" | 金额 ")
                append(feeDesc)
            }
            if (senderTitle.isNotEmpty()) {
                append(" | ")
                append(senderTitle)
            }
        }
        return sanitizeDigits(summary)
    }

    /** System messages such as group collection or red packet claim notices (type=10000) */
    private fun parseGroupSystem(values: ContentValues): String? {
        val content = values.getAsString("content")?.trim().orEmpty()
        if (content.isEmpty()) return null
        val hasMoney = Regex("(?:¥|￥)\\s*\\d+(?:\\.\\d{1,2})?|\\d+(?:\\.\\d{1,2})?\\s*元").containsMatchIn(content)
        if (!hasMoney) return null
        if (!content.contains("群收款") && !content.contains("红包") && !content.contains("转账") && !content.contains("零钱")) {
            return null
        }
        val clean = content.replace(Regex("<[^>]+>"), "").replace(Regex("\\s+"), " ").trim()
        return sanitizeDigits("微信系统通知 | $clean")
    }

    /** AppMessage transfer fallback (table=AppMessage, type=2000) */
    private fun parseAppMsgTransfer(values: ContentValues): String? {
        val xml = values.getAsString("xml") ?: return null
        val feeDesc = extractXmlTag(xml, "feedesc").orEmpty()
        if (feeDesc.isEmpty()) return null
        val memo = extractXmlTag(xml, "pay_memo").orEmpty()
        val summary = buildString {
            append("微信转账支付 | 金额 ")
            append(feeDesc)
            if (memo.isNotEmpty()) append(" | 备注 $memo")
        }
        return sanitizeDigits(summary)
    }

    private fun extractXmlTag(xml: String, tag: String): String? {
        val regex = Regex("<$tag>(?:<!\\[CDATA\\[)?(.*?)(?:\\]\\]>)?<\\/$tag>", RegexOption.DOT_MATCHES_ALL)
        return regex.find(xml)?.groupValues?.getOrNull(1)?.trim()
    }

    private fun sanitizeDigits(text: String): String {
        return LONG_DIGITS_PATTERN.replace(text) { m ->
            val v = m.value
            if (v.length <= 8) v else "${v.take(2)}****${v.takeLast(4)}"
        }
    }

    private fun dispatchToIngest(rawText: String) {
        val app = resolveCurrentApplication() ?: return
        executor.execute {
            try {
                val bundle = Bundle().apply {
                    putString("source", "WECHAT")
                    putString("raw_text", rawText)
                }
                val reply = app.contentResolver.call(INGEST_URI, "ingest_bill", null, bundle)
                val status = reply?.getString("status") ?: "NO_REPLY"
                module.log(Log.INFO, TAG, "event=wechat_wcdb_dispatched status=$status")
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "event=wechat_wcdb_dispatch_failed", t)
            }
        }
    }

    private fun resolveCurrentApplication(): Application? {
        return try {
            val activityThread = Class.forName("android.app.ActivityThread")
            val method = activityThread.getDeclaredMethod("currentApplication")
            method.isAccessible = true
            method.invoke(null) as? Application
        } catch (_: Throwable) {
            null
        }
    }

    private companion object {
        const val TAG = "LspLedgerXposed"
        val INGEST_URI: Uri = Uri.parse("content://com.lspledger.app.ingest")

        val WCDB_CANDIDATE_CLASSES = listOf(
            "com.tencent.wcdb.database.SQLiteDatabase",
            "com.tencent.wcdb.compat.SQLiteDatabase"
        )

        const val TABLE_MESSAGE = "message"
        const val TABLE_APP_MESSAGE = "AppMessage"

        const val TYPE_MSG_BOX = 318767153
        const val TYPE_TRANSFER = 419430449
        const val TYPE_GROUP_SYSTEM = 10000
        const val TYPE_RED_PACKAGE = 436207665
        const val APPMSG_TYPE_TRANSFER = 2000
        val WATCHED_MSG_TYPES = setOf(TYPE_MSG_BOX, TYPE_TRANSFER, TYPE_GROUP_SYSTEM, TYPE_RED_PACKAGE)

        val PAY_BOX_KEYWORDS = listOf(
            "微信支付", "付款", "收款", "扣费", "消费", "退款", "到账", "零钱通", "转账", "红包", "账单"
        )
        val LONG_DIGITS_PATTERN = Regex("\\d{8,}")
    }
}
