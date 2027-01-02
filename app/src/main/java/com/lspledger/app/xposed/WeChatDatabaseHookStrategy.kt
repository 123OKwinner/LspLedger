package com.lspledger.app.xposed

import android.app.Application
import android.content.ContentValues
import android.net.Uri
import android.os.Bundle
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * WeChat WCDB hook strategy (installed on the post-Tinker runtime ClassLoader).
 *
 * Captures complete raw payloads for payment/transfer/red-packet/system rows in `message`
 * and `AppMessage` tables (ignoring normal chat text/image/voice types) and forwards the
 * full raw message directly to `BillIngestProvider` so `raw_events` preserves the exact source data.
 */
class WeChatDatabaseHookStrategy(
    private val module: XposedModule,
    private val classLoader: ClassLoader,
    private val application: Application? = null
) {
    private val executor = Executors.newSingleThreadExecutor()
    private val seenTables = ConcurrentHashMap.newKeySet<String>()
    private val recentRows = ConcurrentHashMap<Int, Long>()

    fun install(): Boolean {
        var hookedCount = 0
        for (className in WCDB_CANDIDATE_CLASSES) {
            val clazz = runCatching { classLoader.loadClass(className) }.getOrNull() ?: continue
            val methods = listOfNotNull(
                runCatching {
                    clazz.getDeclaredMethod(
                        "insertWithOnConflict",
                        String::class.java,
                        String::class.java,
                        ContentValues::class.java,
                        Int::class.javaPrimitiveType
                    )
                }.getOrNull(),
                runCatching {
                    clazz.getDeclaredMethod(
                        "insert",
                        String::class.java,
                        String::class.java,
                        ContentValues::class.java
                    )
                }.getOrNull(),
                runCatching {
                    clazz.getDeclaredMethod(
                        "replace",
                        String::class.java,
                        String::class.java,
                        ContentValues::class.java
                    )
                }.getOrNull(),
                runCatching {
                    clazz.getDeclaredMethod(
                        "updateWithOnConflict",
                        String::class.java,
                        ContentValues::class.java,
                        String::class.java,
                        Array<String>::class.java,
                        Int::class.javaPrimitiveType
                    )
                }.getOrNull()
            )

            for (method in methods) {
                method.isAccessible = true
                val isUpdate = method.name == "updateWithOnConflict"
                module.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val result = chain.proceed()
                        try {
                            val table = chain.args.getOrNull(0) as? String
                            val values = (if (isUpdate) chain.args.getOrNull(1) else chain.args.getOrNull(2)) as? ContentValues
                            if (table != null && values != null) {
                                if (seenTables.size < 12 && seenTables.add(table)) {
                                    module.log(Log.INFO, TAG, "event=wcdb_alive method=${method.name} table=$table")
                                }
                                handleRowWrite(table, values)
                            }
                        } catch (t: Throwable) {
                            module.log(Log.WARN, TAG, "event=wechat_db_inspect_error", t)
                        }
                        result
                    }
                hookedCount++
            }
            module.log(Log.INFO, TAG, "event=wechat_wcdb_hooked class=$className methods=${methods.size}")
        }
        return hookedCount > 0
    }

    private fun handleRowWrite(table: String, values: ContentValues) {
        if (table != TABLE_MESSAGE && table != TABLE_APP_MESSAGE) return
        val type = values.getAsInteger("type") ?: return

        val rawBody = when (table) {
            TABLE_MESSAGE -> {
                if (type !in WATCHED_MSG_TYPES) return
                val content = values.getAsString("content").orEmpty().trim()
                if (content.isEmpty()) return
                if (type == TYPE_GROUP_SYSTEM && !SYSTEM_BILL_KEYWORDS.any { content.contains(it) }) {
                    return
                }
                if ((type == TYPE_APP_MSG || type == TYPE_SERVICE_BIZ) && !looksLikeWeChatBillCard(content)) {
                    return
                }
                content
            }
            TABLE_APP_MESSAGE -> {
                // Skip AppMessage type=2000 (transfer summary): it lacks isSend/paysubtype and fires prematurely
                // before the user accepts an incoming transfer; table=message type=419430449 carries full status.
                if (type != APPMSG_TYPE_ARTICLE) return
                val xml = values.getAsString("xml").orEmpty().trim()
                val title = values.getAsString("title").orEmpty().trim()
                val desc = values.getAsString("description").orEmpty().trim()
                val combined = xml.ifEmpty { listOf(title, desc).filter { it.isNotEmpty() }.joinToString(" | ") }
                if (combined.isEmpty()) return
                if (!SYSTEM_BILL_KEYWORDS.any { combined.contains(it) }) {
                    return
                }
                combined
            }
            else -> return
        }

        // Deduplicate rapid insert + update on the same message row
        val now = System.currentTimeMillis()
        val dedupKey = (table.hashCode() * 31 + type) * 31 + rawBody.hashCode()
        val prev = recentRows.put(dedupKey, now)
        if (prev != null && now - prev < DEDUP_WINDOW_MS) return
        if (recentRows.size > 128) {
            recentRows.entries.removeIf { now - it.value > DEDUP_WINDOW_MS }
        }

        val isSend = values.getAsInteger("isSend")
        if (table == TABLE_MESSAGE && type == TYPE_TRANSFER) {
            // Skip "微信转账已被接收" (paySubType=3, isSend=0): we already recorded the outgoing
            // transfer when the user sent it (paySubType=1, isSend=1); recipient accepting it
            // does not move new money and previously caused a duplicate INCOME entry!
            val paySubType = extractXmlTag(rawBody, "paysubtype")
            if (paySubType == "3" && isSend == 0) {
                return
            }
        }
        if (table == TABLE_MESSAGE && type == TYPE_RED_PACKAGE) {
            // Skip unclaimed incoming red packet bubbles in group/private chats (isSend != 1),
            // and skip red packet bubbles without explicit <feedesc> amount (actual claimed red packets
            // are captured accurately by WeChatNetSceneHookStrategy with receiveStatus==2 & exact amount,
            // while outgoing red packet payments are captured by 微信支付凭证 type=318767153).
            val feeDesc = extractXmlTag(rawBody, "feedesc")
            if (isSend != 1 || feeDesc.isEmpty()) {
                return
            }
        }
        if (table == TABLE_MESSAGE && type == TYPE_GROUP_SYSTEM &&
            rawBody.contains("SystemMessages_HongbaoIcon")
        ) {
            // System notice "你领取了xxx的红包" carries no amount; WECHAT_LUCKY already has exact cents.
            return
        }

        val talker = values.getAsString("talker").orEmpty()
        val chatUser = WeChatRuntimeCache.resolveUser(talker)
        val payTools = WeChatRuntimeCache.getPayTools()
        val payShop = WeChatRuntimeCache.getPayShop()
        val summaryLine = extractReadableSummary(table, type, isSend, rawBody, chatUser, payTools, payShop)

        module.log(
            Log.INFO,
            TAG,
            "event=wechat_db_raw table=$table type=$type isSend=$isSend talker=$talker len=${rawBody.length}"
        )

        val fullRaw = buildString {
            append("[WCDB table=$table type=$type isSend=$isSend")
            if (chatUser.isNotEmpty()) append(" user=$chatUser")
            if (payTools.isNotEmpty()) append(" payTools=$payTools")
            append("]\n")
            if (summaryLine.isNotEmpty()) {
                append(summaryLine)
                append("\n")
            }
            append(rawBody.take(MAX_RAW_LEN))
        }
        dispatchToIngest(fullRaw)
    }

    private fun extractReadableSummary(
        table: String,
        type: Int,
        isSend: Int?,
        rawBody: String,
        chatUser: String,
        payTools: String,
        payShop: String
    ): String {
        val parts = mutableListOf<String>()
        val title = extractXmlTag(rawBody, "title")
        val des = extractXmlTag(rawBody, "des")
        val displayName = extractXmlTag(rawBody, "display_name")
        val feeDesc = extractXmlTag(rawBody, "feedesc")
        val paySubType = extractXmlTag(rawBody, "paysubtype")
        val payMemo = extractXmlTag(rawBody, "pay_memo")
        val senderTitle = extractXmlTag(rawBody, "sendertitle")
        val receiverTitle = extractXmlTag(rawBody, "receivertitle")
        val wishing = extractXmlTag(rawBody, "wishing")

        when {
            type == TYPE_TRANSFER || (table == TABLE_APP_MESSAGE && type == APPMSG_TYPE_TRANSFER) -> {
                val directionHint = when (paySubType) {
                    "1" -> if (isSend == 1) "微信转账转出" else "收到微信转账待收款"
                    "3" -> if (isSend == 1) "微信转账已收款" else "微信转账已被接收"
                    "4" -> "微信转账已退回"
                    else -> if (isSend == 1) "微信转账转出" else "收到微信转账"
                }
                parts.add(directionHint)
                if (feeDesc.isNotEmpty()) parts.add(feeDesc)
                if (chatUser.isNotEmpty()) parts.add("对方:$chatUser")
                if (payMemo.isNotEmpty()) parts.add("备注:$payMemo")
            }
            type == TYPE_RED_PACKAGE -> {
                val directionHint = if (isSend == 1) "发出红包" else "收到红包"
                parts.add(directionHint)
                if (senderTitle.isNotEmpty() && isSend == 1) parts.add(senderTitle)
                if (receiverTitle.isNotEmpty() && isSend != 1) parts.add(receiverTitle)
                if (wishing.isNotEmpty()) parts.add(wishing)
                if (chatUser.isNotEmpty()) parts.add("对方:$chatUser")
            }
            type == TYPE_MSG_BOX || type == TYPE_APP_MSG || type == TYPE_SERVICE_BIZ ||
                (table == TABLE_APP_MESSAGE && type == APPMSG_TYPE_ARTICLE) -> {
                if (title.isNotEmpty()) parts.add(title)
                if (displayName.isNotEmpty() && displayName != "微信支付") parts.add("商户:$displayName")
                if (des.isNotEmpty()) parts.add(des.replace("\n", " "))
            }
            type == TYPE_GROUP_SYSTEM -> {
                if (chatUser.isNotEmpty()) parts.add("会话:$chatUser")
            }
        }

        if (payTools.isNotEmpty()) parts.add("方式:$payTools")
        if (payShop.isNotEmpty()) parts.add("对象:$payShop")
        return parts.joinToString(" | ")
    }

    private fun looksLikeWeChatBillCard(content: String): Boolean {
        // Relaxed front-end filter: pass any card containing a bill/payment keyword + a digit,
        // and let local AI accurately decide bill vs non-bill.
        if (!SYSTEM_BILL_KEYWORDS.any { content.contains(it) }) return false
        return CARD_AMOUNT_REGEX.containsMatchIn(content)
    }

    private fun extractXmlTag(xml: String, tag: String): String {
        val open = "<$tag>"
        val close = "</$tag>"
        val start = xml.indexOf(open)
        if (start < 0) return ""
        val end = xml.indexOf(close, start + open.length)
        if (end < 0) return ""
        return xml.substring(start + open.length, end)
            .removePrefix("<![CDATA[")
            .removeSuffix("]]>")
            .trim()
    }

    private fun dispatchToIngest(rawText: String) {
        val app = application ?: resolveCurrentApplication() ?: return
        executor.execute {
            BillIngestDispatcher.dispatch(module, app, "WECHAT_DB", rawText, "wechat_wcdb_dispatched")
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
        const val MAX_RAW_LEN = 6000
        const val DEDUP_WINDOW_MS = 5_000L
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
        const val TYPE_APP_MSG = 49
        const val TYPE_SERVICE_BIZ = 285212721
        val WATCHED_MSG_TYPES = setOf(
            TYPE_MSG_BOX,
            TYPE_TRANSFER,
            TYPE_GROUP_SYSTEM,
            TYPE_RED_PACKAGE,
            TYPE_APP_MSG,
            TYPE_SERVICE_BIZ
        )

        const val APPMSG_TYPE_ARTICLE = 5
        const val APPMSG_TYPE_TRANSFER = 2000

        val SYSTEM_BILL_KEYWORDS = listOf(
            "支付", "收款", "付款", "扣款", "扣费", "退款", "退回", "账单", "转账",
            "红包", "群收款", "零钱", "消费", "到账", "乘车", "免密", "实付", "交易", "￥", "¥"
        )
        val CARD_AMOUNT_REGEX = Regex("\\d+(?:\\.\\d{1,2})?")
    }
}
