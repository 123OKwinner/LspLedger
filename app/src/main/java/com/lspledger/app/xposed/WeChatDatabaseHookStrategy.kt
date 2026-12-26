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
 * WeChat WCDB hook strategy.
 *
 * Captures complete raw payloads for payment/transfer/red-packet/system rows in `message`
 * and `AppMessage` tables (ignoring normal chat text/image/voice types) and forwards the
 * full raw message directly to `BillIngestProvider` so `raw_events` preserves the exact source data.
 */
class WeChatDatabaseHookStrategy(
    private val module: XposedModule,
    private val classLoader: ClassLoader
) {
    private val executor = Executors.newSingleThreadExecutor()
    private val seenTables = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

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
                                handleInsert(table, values)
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

    private fun handleInsert(table: String, values: ContentValues) {
        if (table != TABLE_MESSAGE && table != TABLE_APP_MESSAGE) return
        val type = values.getAsInteger("type") ?: return

        if (table == TABLE_MESSAGE && type !in WATCHED_MSG_TYPES) return

        val isSend = values.getAsInteger("isSend")
        val talker = values.getAsString("talker").orEmpty()
        val rawBody = when (table) {
            TABLE_MESSAGE -> values.getAsString("content").orEmpty()
            TABLE_APP_MESSAGE -> values.getAsString("xml")
                ?.ifBlank { values.getAsString("description").orEmpty() }
                .orEmpty()
            else -> ""
        }.trim()

        if (rawBody.isEmpty()) return

        module.log(Log.INFO, TAG, "event=wechat_db_raw table=$table type=$type isSend=$isSend len=${rawBody.length}")

        val fullRaw = buildString {
            append("[WCDB table=$table type=$type isSend=$isSend")
            if (talker.isNotEmpty()) append(" talker=$talker")
            append("]\n")
            append(rawBody.take(MAX_RAW_LEN))
        }
        dispatchToIngest(fullRaw)
    }

    private fun dispatchToIngest(rawText: String) {
        val app = resolveCurrentApplication() ?: return
        executor.execute {
            try {
                val bundle = Bundle().apply {
                    putString("source", "WECHAT_DB")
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
        const val MAX_RAW_LEN = 1800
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
        val WATCHED_MSG_TYPES = setOf(TYPE_MSG_BOX, TYPE_TRANSFER, TYPE_GROUP_SYSTEM, TYPE_RED_PACKAGE)
    }
}
