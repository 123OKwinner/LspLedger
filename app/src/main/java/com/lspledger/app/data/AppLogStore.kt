package com.lspledger.app.data

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lightweight rolling diagnostic log store (capped at 64 KB on disk, never logs secrets).
 * Captures Hook ingestion, Local AI inference, overlay popup, and WebDAV sync events.
 */
object AppLogStore {
    private const val FILENAME = "lspledger_diag.log"
    private const val MAX_BYTES = 64 * 1024L
    private val lock = Any()
    private val timeFmt = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
    }

    fun log(context: Context?, tag: String, message: String) {
        Log.i(tag, message)
        val appCtx = context?.applicationContext ?: return
        val ts = timeFmt.get()?.format(Date()) ?: ""
        val line = "$ts [$tag] $message\n"
        synchronized(lock) {
            try {
                val file = File(appCtx.filesDir, FILENAME)
                if (file.exists() && file.length() > MAX_BYTES) {
                    val kept = file.readLines(Charsets.UTF_8).takeLast(120).joinToString("\n") + "\n"
                    file.writeText(kept, Charsets.UTF_8)
                }
                file.appendText(line, Charsets.UTF_8)
            } catch (_: Throwable) {
                // ignore disk errors
            }
        }
    }

    fun readRecentLines(context: Context, limit: Int = 120): String {
        synchronized(lock) {
            return try {
                val file = File(context.applicationContext.filesDir, FILENAME)
                if (!file.exists()) return "暂无运行日志"
                file.readLines(Charsets.UTF_8).takeLast(limit).asReversed().joinToString("\n")
            } catch (_: Throwable) {
                "读取日志失败"
            }
        }
    }

    fun clear(context: Context) {
        synchronized(lock) {
            runCatching { File(context.applicationContext.filesDir, FILENAME).delete() }
        }
    }
}
