package com.lspledger.app.engine

import android.content.Context
import android.net.Uri
import android.util.Log
import com.lspledger.app.data.CategoryEntity
import com.lspledger.app.data.RecordType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToLong

data class LocalSlmResult(
    val ok: Boolean,
    val isBill: Boolean = false,
    val recordType: RecordType = RecordType.EXPENSE,
    val amountCents: Long? = null,
    val category: String = "其他支出",
    val note: String = "",
    val latencyMs: Long = 0L,
    val rawOutput: String = "",
    val error: String? = null
)

/**
 * On-device Small Language Model (SLM) bill recognition engine powered by llama.cpp + Qwen2.5-0.5B-Instruct (Q4_K_M).
 * Runs 100% locally offline on ARM64 NEON+dotprod CPU with zero network calls during inference.
 */
object LocalSlmEngine {
    private const val TAG = "LspLedgerSLM"
    const val DEFAULT_MODEL_FILENAME = "qwen2.5-0.5b-instruct-q4_k_m.gguf"
    const val MODEL_DISPLAY_NAME = "Qwen2.5-0.5B-Instruct (Q4_K_M, ~400MB)"

    // Official Alibaba ModelScope mirror (fast in China) + HF-Mirror fallback
    const val PRIMARY_MODEL_URL =
        "https://modelscope.cn/models/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/master/qwen2.5-0.5b-instruct-q4_k_m.gguf"
    const val BACKUP_MODEL_URL =
        "https://hf-mirror.com/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf"

    private const val MIN_VALID_MODEL_BYTES = 50L * 1024L * 1024L // 50 MB sanity check
    private const val IDLE_UNLOAD_SECONDS = 120L // Auto-free RAM after 2 minutes of inactivity
    private val cancelDownloadFlag = AtomicBoolean(false)
    private val idleScheduler = Executors.newSingleThreadScheduledExecutor()
    @Volatile
    private var idleUnloadFuture: ScheduledFuture<*>? = null

    private fun resetIdleUnloadTimer() {
        idleUnloadFuture?.cancel(false)
        idleUnloadFuture = idleScheduler.schedule(
            {
                if (isModelLoadedInMemory()) {
                    Log.i(TAG, "Auto-unloading local SLM after ${IDLE_UNLOAD_SECONDS}s idle to save RAM")
                    unloadModel()
                }
            },
            IDLE_UNLOAD_SECONDS,
            TimeUnit.SECONDS
        )
    }

    fun getModelsDir(context: Context): File {
        val dir = context.applicationContext.getExternalFilesDir("models")
            ?: File(context.applicationContext.filesDir, "models")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getModelFile(context: Context): File {
        val dir = getModelsDir(context)
        val defaultFile = File(dir, DEFAULT_MODEL_FILENAME)
        if (defaultFile.exists() && defaultFile.length() >= MIN_VALID_MODEL_BYTES) {
            return defaultFile
        }
        // Also accept any user-imported .gguf file placed in models/
        val anyGguf = dir.listFiles()
            ?.firstOrNull { it.isFile && it.name.endsWith(".gguf", ignoreCase = true) && it.length() >= MIN_VALID_MODEL_BYTES }
        return anyGguf ?: defaultFile
    }

    fun isModelAvailable(context: Context): Boolean {
        val f = getModelFile(context)
        return f.exists() && f.length() >= MIN_VALID_MODEL_BYTES
    }

    fun getModelSizeMb(context: Context): Double {
        val f = getModelFile(context)
        return if (f.exists()) f.length() / (1024.0 * 1024.0) else 0.0
    }

    fun isModelLoadedInMemory(): Boolean =
        LocalSlmNative.isLibraryLoaded && LocalSlmNative.nativeIsLoaded()

    fun cancelDownload() {
        cancelDownloadFlag.set(true)
    }

    fun deleteModel(context: Context): Boolean {
        unloadModel()
        val dir = getModelsDir(context)
        var deleted = false
        dir.listFiles()?.forEach { f ->
            if (f.isFile && (f.name.endsWith(".gguf", true) || f.name.endsWith(".tmp", true))) {
                if (f.delete()) deleted = true
            }
        }
        return deleted
    }

    fun unloadModel() {
        if (LocalSlmNative.isLibraryLoaded) {
            LocalSlmNative.nativeUnloadModel()
        }
    }

    fun ensureLoadedSync(context: Context): Boolean {
        if (!LocalSlmNative.isLibraryLoaded) return false
        val file = getModelFile(context)
        if (!file.exists() || file.length() < MIN_VALID_MODEL_BYTES) return false
        if (LocalSlmNative.nativeIsLoaded()) return true

        val cores = Runtime.getRuntime().availableProcessors()
        val threads = cores.coerceIn(2, 4)
        return LocalSlmNative.nativeLoadModel(file.absolutePath, 1536, threads)
    }

    suspend fun downloadModel(
        context: Context,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        cancelDownloadFlag.set(false)
        val urls = listOf(PRIMARY_MODEL_URL, BACKUP_MODEL_URL)
        var lastError: Throwable? = null

        for (urlStr in urls) {
            if (cancelDownloadFlag.get()) {
                return@withContext Result.failure(IllegalStateException("下载已取消"))
            }
            val attempt = runCatching {
                downloadFromUrl(context, urlStr, onProgress)
            }
            if (attempt.isSuccess) return@withContext attempt
            lastError = attempt.exceptionOrNull()
            Log.w(TAG, "Model download failed from $urlStr: ${lastError?.message}")
        }
        Result.failure(lastError ?: IllegalStateException("模型下载失败"))
    }

    private fun downloadFromUrl(
        context: Context,
        initialUrl: String,
        onProgress: (Long, Long) -> Unit
    ): File {
        var currentUrl = initialUrl
        var conn: HttpURLConnection? = null
        var redirects = 0

        while (redirects < 6) {
            val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 30_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "LspLedger/1.0")
            }
            val code = c.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = c.getHeaderField("Location")
                    ?: throw IllegalStateException("重定向缺少 Location")
                c.disconnect()
                currentUrl = URL(URL(currentUrl), loc).toString()
                redirects++
                continue
            }
            if (code !in 200..299) {
                c.disconnect()
                throw IllegalStateException("HTTP $code")
            }
            conn = c
            break
        }

        val activeConn = conn ?: throw IllegalStateException("重定向次数过多")
        val targetFile = File(getModelsDir(context), DEFAULT_MODEL_FILENAME)
        val tmpFile = File(getModelsDir(context), "$DEFAULT_MODEL_FILENAME.tmp")
        if (tmpFile.exists()) tmpFile.delete()

        try {
            val totalBytes = activeConn.contentLengthLong.takeIf { it > 0 } ?: (491L * 1024L * 1024L)
            var downloaded = 0L
            var lastNotifyTime = 0L

            activeConn.inputStream.use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelDownloadFlag.get()) {
                            throw IllegalStateException("下载已取消")
                        }
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastNotifyTime >= 180L) {
                            lastNotifyTime = now
                            onProgress(downloaded, totalBytes)
                        }
                    }
                }
            }
            onProgress(downloaded, totalBytes)
            if (downloaded < MIN_VALID_MODEL_BYTES) {
                throw IllegalStateException("下载文件不完整（仅 ${downloaded / 1024 / 1024} MB）")
            }
            if (targetFile.exists()) targetFile.delete()
            if (!tmpFile.renameTo(targetFile)) {
                throw IllegalStateException("保存模型文件失败")
            }
            return targetFile
        } catch (t: Throwable) {
            tmpFile.delete()
            throw t
        } finally {
            activeConn.disconnect()
        }
    }

    suspend fun importModelFromUri(context: Context, uri: Uri): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val targetFile = File(getModelsDir(context), DEFAULT_MODEL_FILENAME)
            val tmpFile = File(getModelsDir(context), "$DEFAULT_MODEL_FILENAME.tmp")
            if (tmpFile.exists()) tmpFile.delete()
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tmpFile).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            } ?: throw IllegalStateException("无法读取所选文件")
            if (tmpFile.length() < MIN_VALID_MODEL_BYTES) {
                tmpFile.delete()
                throw IllegalStateException("文件过小，不是有效的 GGUF 模型")
            }
            unloadModel()
            if (targetFile.exists()) targetFile.delete()
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.delete()
                throw IllegalStateException("导入模型失败")
            }
            targetFile
        }
    }

    /**
     * Synchronous single-shot bill recognition using local Qwen2.5-0.5B-Instruct.
     * Pre-seeds '{' in the assistant turn so the 0.5B model emits compact JSON immediately.
     */
    fun parseBillSync(
        context: Context,
        source: String,
        rawText: String,
        categories: List<CategoryEntity>,
        customHabitPrompt: String = ""
    ): LocalSlmResult {
        val startMs = System.currentTimeMillis()
        if (!LocalSlmNative.isLibraryLoaded) {
            return LocalSlmResult(ok = false, error = "本地推理库未加载")
        }
        if (!ensureLoadedSync(context)) {
            return LocalSlmResult(ok = false, error = "未找到本地模型或加载失败，请先下载或导入 GGUF 模型")
        }

        val expenseNames = categories.filter { it.type == RecordType.EXPENSE }.map { it.name }
            .ifEmpty { listOf("餐饮", "交通", "购物", "娱乐", "生活缴费", "医疗", "红包", "转账", "其他支出") }
        val incomeNames = categories.filter { it.type == RecordType.INCOME }.map { it.name }
            .ifEmpty { listOf("工资", "红包", "转账", "退款", "理财收益", "其他收入") }

        val cleanRaw = preprocessRawForSlm(rawText)
        val habitLine = if (customHabitPrompt.isNotBlank()) {
            "\n用户习惯：${customHabitPrompt.trim().take(120)}"
        } else {
            ""
        }

        val prompt = buildString {
            append("<|im_start|>system\n")
            append("你是中文记账分类助手。根据支付信息输出一行JSON，不要解释。\n")
            append("字段：is_bill(布尔), type(EXPENSE或INCOME), amount(数字元), category(必须从候选分类中选), note(<=12字摘要)。\n")
            append("支出候选：").append(expenseNames.joinToString("/")).append("\n")
            append("收入候选：").append(incomeNames.joinToString("/")).append("\n")
            append("判断规则：\n")
            append("- 付款/消费/扣款/发红包/转出 -> EXPENSE；收到转账/已收款/收红包/到账/退款 -> INCOME。\n")
            append("- 转账选「转账」，红包选「红包」，餐饮/外卖/咖啡/奶茶选「餐饮」，打车/地铁/加油选「交通」。\n")
            append("- amount必须严格取自用户输入中的实际金额，严禁编造或照抄示例。")
            append(habitLine)
            append("<|im_end|>\n")
            append("<|im_start|>user\n微信转账已收款 | ￥50.00 | 对方:张三<|im_end|>\n")
            append("<|im_start|>assistant\n{\"is_bill\":true,\"type\":\"INCOME\",\"amount\":50.0,\"category\":\"转账\",\"note\":\"张三转账\"}<|im_end|>\n")
            append("<|im_start|>user\n微信支付 | 瑞幸咖啡 付款14.90元<|im_end|>\n")
            append("<|im_start|>assistant\n{\"is_bill\":true,\"type\":\"EXPENSE\",\"amount\":14.9,\"category\":\"餐饮\",\"note\":\"瑞幸咖啡\"}<|im_end|>\n")
            append("<|im_start|>user\n微信红包 | 发出红包 20.00元<|im_end|>\n")
            append("<|im_start|>assistant\n{\"is_bill\":true,\"type\":\"EXPENSE\",\"amount\":20.0,\"category\":\"红包\",\"note\":\"微信红包\"}<|im_end|>\n")
            append("<|im_start|>user\n").append(cleanRaw).append("<|im_end|>\n")
            append("<|im_start|>assistant\n{")
        }

        val rawGen = LocalSlmNative.nativeInfer(prompt, 80)
        resetIdleUnloadTimer()
        val latencyMs = System.currentTimeMillis() - startMs
        val fullJsonText = "{" + rawGen.trim()

        if (rawGen.isBlank()) {
            return LocalSlmResult(
                ok = false,
                latencyMs = latencyMs,
                rawOutput = fullJsonText,
                error = "本地模型未返回结果"
            )
        }

        return parseSlmJson(fullJsonText, expenseNames, incomeNames, latencyMs)
    }

    /**
     * Unified entry point that dispatches to whichever local AI model the user selected:
     * - Plan B: Lightweight on-device semantic classifier (<5ms, zero RAM overhead, learns from user history)
     * - Plan C: Qwen2.5-0.5B-Instruct GGUF via llama.cpp (KleidiAI + i8mm accelerated)
     */
    fun parseBillWithSelectedBackend(
        context: Context,
        source: String,
        rawText: String,
        categories: List<CategoryEntity>,
        customHabitPrompt: String = ""
    ): LocalSlmResult {
        val backend = com.lspledger.app.data.AppPreferences(context).getLocalAiBackend()
        return when (backend) {
            com.lspledger.app.data.LocalAiBackend.PLAN_B_SEMANTIC -> {
                LocalSemanticClassifier.parseBillSync(context, source, rawText, categories)
            }
            com.lspledger.app.data.LocalAiBackend.PLAN_C_SLM -> {
                parseBillSync(context, source, rawText, categories, customHabitPrompt)
            }
        }
    }

    fun isSelectedBackendReady(context: Context): Boolean {
        val backend = com.lspledger.app.data.AppPreferences(context).getLocalAiBackend()
        return when (backend) {
            com.lspledger.app.data.LocalAiBackend.PLAN_B_SEMANTIC -> true
            com.lspledger.app.data.LocalAiBackend.PLAN_C_SLM -> isModelAvailable(context)
        }
    }

    /**
     * Strip bulky WeChat/Alipay XML/JSON boilerplate before feeding text to the 0.5B SLM.
     * Keeps the concise human-readable summary lines and key XML text fields (<title>, <des>, <feedesc>, <pay_memo>),
     * cutting prompt tokens by ~80% (much faster & far more accurate).
     */
    internal fun preprocessRawForSlm(rawText: String): String {
        val trimmed = rawText.trim()
        val xmlStart = trimmed.indexOf("<msg")
        if (xmlStart >= 0) {
            val headerLines = trimmed.substring(0, xmlStart)
                .lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("[WCDB ") }
            val xmlPart = trimmed.substring(xmlStart)
            val extractedTags = listOf("title", "des", "feedesc", "pay_memo", "receivertitle", "sendertitle")
                .mapNotNull { tag ->
                    val regex = Regex("<$tag>(?:<!\\[CDATA\\[)?(.*?)(?:\\]\\]>)?\\s*</$tag>", RegexOption.DOT_MATCHES_ALL)
                    regex.find(xmlPart)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
                }
                .distinct()
            val combined = (headerLines + extractedTags).distinct().joinToString(" | ")
            if (combined.isNotBlank()) return combined.take(220)
        }
        return trimmed
            .replace(Regex("\\[WCDB [^\\]]+\\]\\s*"), "")
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(220)
    }

    private fun parseSlmJson(
        text: String,
        expenseNames: List<String>,
        incomeNames: List<String>,
        latencyMs: Long
    ): LocalSlmResult {
        val start = text.indexOf('{')
        val end = text.indexOf('}', startIndex = maxOf(0, start))
        val jsonSlice = if (start >= 0 && end > start) text.substring(start, end + 1) else text

        return try {
            val obj = JSONObject(jsonSlice)
            val isBill = obj.optBoolean("is_bill", true)
            val typeStr = obj.optString("type", "EXPENSE").trim().uppercase()
            val recordType = if (typeStr == "INCOME" || typeStr == "收入") RecordType.INCOME else RecordType.EXPENSE

            val amountDouble = when (val rawAmt = obj.opt("amount")) {
                is Number -> rawAmt.toDouble()
                is String -> rawAmt.replace("¥", "").replace("￥", "").replace(",", "").trim().toDoubleOrNull() ?: 0.0
                else -> 0.0
            }
            val amountCents = if (amountDouble > 0.0) (amountDouble * 100.0).roundToLong() else null

            val rawCategory = obj.optString("category", "").trim()
            val allowed = if (recordType == RecordType.EXPENSE) expenseNames else incomeNames
            val matchedCategory = allowed.firstOrNull { it == rawCategory }
                ?: allowed.firstOrNull { rawCategory.contains(it) || it.contains(rawCategory) }
                ?: if (recordType == RecordType.EXPENSE) "其他支出" else "其他收入"

            val note = obj.optString("note", "").trim().take(24)

            LocalSlmResult(
                ok = true,
                isBill = isBill,
                recordType = recordType,
                amountCents = amountCents,
                category = matchedCategory,
                note = note,
                latencyMs = latencyMs,
                rawOutput = jsonSlice
            )
        } catch (t: Throwable) {
            LocalSlmResult(
                ok = false,
                latencyMs = latencyMs,
                rawOutput = text,
                error = "JSON 解析失败: ${t.message}"
            )
        }
    }
}
