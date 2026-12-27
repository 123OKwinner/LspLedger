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

enum class SlmVariant(
    val filename: String,
    val displayName: String,
    val approxSizeLabel: String,
    val approxBytes: Long,
    val primaryUrl: String,
    val backupUrl: String,
    val disableThinking: Boolean = false
) {
    QWEN_0_5B(
        filename = "qwen2.5-0.5b-instruct-q4_0.gguf",
        displayName = "Qwen2.5-0.5B-Instruct (Q4_0 极速版)",
        approxSizeLabel = "~350MB",
        approxBytes = 353L * 1024L * 1024L,
        primaryUrl = "https://modelscope.cn/models/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/master/qwen2.5-0.5b-instruct-q4_0.gguf",
        backupUrl = "https://hf-mirror.com/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_0.gguf"
    ),
    QWEN_1_5B(
        filename = "qwen2.5-1.5b-instruct-q4_0.gguf",
        displayName = "Qwen2.5-1.5B-Instruct (Q4_0 高准度版)",
        approxSizeLabel = "~935MB",
        approxBytes = 935L * 1024L * 1024L,
        primaryUrl = "https://modelscope.cn/models/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/master/qwen2.5-1.5b-instruct-q4_0.gguf",
        backupUrl = "https://hf-mirror.com/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_0.gguf"
    ),
    QWEN3_0_6B(
        filename = "qwen3-0.6b-q4_0.gguf",
        displayName = "Qwen3-0.6B (Q4_0 新架构)",
        approxSizeLabel = "~365MB",
        approxBytes = 382L * 1024L * 1024L,
        primaryUrl = "https://modelscope.cn/models/unsloth/Qwen3-0.6B-GGUF/resolve/master/Qwen3-0.6B-Q4_0.gguf",
        backupUrl = "https://hf-mirror.com/unsloth/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q4_0.gguf",
        disableThinking = true
    ),
    QWEN3_5_0_8B(
        filename = "qwen3.5-0.8b-q4_0.gguf",
        displayName = "Qwen3.5-0.8B (Q4_0 最新一代)",
        approxSizeLabel = "~495MB",
        approxBytes = 510L * 1024L * 1024L,
        primaryUrl = "https://modelscope.cn/models/unsloth/Qwen3.5-0.8B-GGUF/resolve/master/Qwen3.5-0.8B-Q4_0.gguf",
        backupUrl = "https://hf-mirror.com/unsloth/Qwen3.5-0.8B-GGUF/resolve/main/Qwen3.5-0.8B-Q4_0.gguf",
        disableThinking = true
    )
}

/**
 * On-device Small Language Model (SLM) bill recognition engine powered by llama.cpp + Qwen2.5 (Q4_0 KleidiAI).
 * Supports both Qwen2.5-0.5B (Plan B) and Qwen2.5-1.5B (Plan C) coexisting on disk.
 * Runs 100% locally offline on ARM64 NEON+dotprod+i8mm CPU with zero network calls during inference.
 */
object LocalSlmEngine {
    private const val TAG = "LspLedgerSLM"
    const val DEFAULT_MODEL_FILENAME = "qwen2.5-0.5b-instruct-q4_0.gguf"

    private const val MIN_VALID_MODEL_BYTES = 50L * 1024L * 1024L // 50 MB sanity check
    private const val IDLE_UNLOAD_SECONDS = 120L // Auto-free RAM after 2 minutes of inactivity
    private val cancelDownloadFlag = AtomicBoolean(false)
    private val idleScheduler = Executors.newSingleThreadScheduledExecutor()
    @Volatile
    private var idleUnloadFuture: ScheduledFuture<*>? = null
    @Volatile
    private var loadedVariant: SlmVariant? = null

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

    fun getModelFile(context: Context, variant: SlmVariant = SlmVariant.QWEN_0_5B): File {
        val dir = getModelsDir(context)
        val exactFile = File(dir, variant.filename)
        if (exactFile.exists() && exactFile.length() >= MIN_VALID_MODEL_BYTES) {
            return exactFile
        }
        // For 0.5B slot, also accept legacy/user-imported .gguf files that don't belong to 1.5B
        if (variant == SlmVariant.QWEN_0_5B) {
            val anyOtherGguf = dir.listFiles()?.firstOrNull {
                it.isFile &&
                    it.name.endsWith(".gguf", ignoreCase = true) &&
                    !it.name.equals(SlmVariant.QWEN_1_5B.filename, ignoreCase = true) &&
                    it.length() >= MIN_VALID_MODEL_BYTES
            }
            if (anyOtherGguf != null) return anyOtherGguf
        }
        return exactFile
    }

    fun isModelAvailable(context: Context, variant: SlmVariant = SlmVariant.QWEN_0_5B): Boolean {
        val f = getModelFile(context, variant)
        return f.exists() && f.length() >= MIN_VALID_MODEL_BYTES
    }

    fun getModelSizeMb(context: Context, variant: SlmVariant = SlmVariant.QWEN_0_5B): Double {
        val f = getModelFile(context, variant)
        return if (f.exists()) f.length() / (1024.0 * 1024.0) else 0.0
    }

    fun isModelLoadedInMemory(variant: SlmVariant? = null): Boolean {
        if (!LocalSlmNative.isLibraryLoaded || !LocalSlmNative.nativeIsLoaded()) return false
        return variant == null || loadedVariant == variant
    }

    fun cancelDownload() {
        cancelDownloadFlag.set(true)
    }

    fun deleteModel(context: Context, variant: SlmVariant = SlmVariant.QWEN_0_5B): Boolean {
        if (loadedVariant == variant) {
            unloadModel()
        }
        val dir = getModelsDir(context)
        var deleted = false
        val target = getModelFile(context, variant)
        if (target.exists() && target.delete()) deleted = true
        val tmp = File(dir, "${variant.filename}.tmp")
        if (tmp.exists() && tmp.delete()) deleted = true
        return deleted
    }

    fun unloadModel() {
        loadedVariant = null
        if (LocalSlmNative.isLibraryLoaded) {
            LocalSlmNative.nativeUnloadModel()
        }
    }

    fun ensureLoadedSync(context: Context, variant: SlmVariant = SlmVariant.QWEN_0_5B): Boolean {
        if (!LocalSlmNative.isLibraryLoaded) return false
        val file = getModelFile(context, variant)
        if (!file.exists() || file.length() < MIN_VALID_MODEL_BYTES) return false
        if (LocalSlmNative.nativeIsLoaded() && loadedVariant == variant) return true

        val cores = Runtime.getRuntime().availableProcessors()
        val threads = cores.coerceIn(2, 4)
        // Compact n_ctx = 512 cuts KV cache RAM by 3x and speeds up initialization
        val ok = LocalSlmNative.nativeLoadModel(file.absolutePath, 512, threads)
        loadedVariant = if (ok) variant else null
        return ok
    }

    suspend fun downloadModel(
        context: Context,
        variant: SlmVariant = SlmVariant.QWEN_0_5B,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        cancelDownloadFlag.set(false)
        val urls = listOf(variant.primaryUrl, variant.backupUrl)
        var lastError: Throwable? = null

        for (urlStr in urls) {
            if (cancelDownloadFlag.get()) {
                return@withContext Result.failure(IllegalStateException("下载已取消"))
            }
            val attempt = runCatching {
                downloadFromUrl(context, variant, urlStr, onProgress)
            }
            if (attempt.isSuccess) return@withContext attempt
            lastError = attempt.exceptionOrNull()
            Log.w(TAG, "Model download failed from $urlStr: ${lastError?.message}")
        }
        Result.failure(lastError ?: IllegalStateException("模型下载失败"))
    }

    private fun downloadFromUrl(
        context: Context,
        variant: SlmVariant,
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
        val targetFile = File(getModelsDir(context), variant.filename)
        val tmpFile = File(getModelsDir(context), "${variant.filename}.tmp")
        if (tmpFile.exists()) tmpFile.delete()

        try {
            val totalBytes = activeConn.contentLengthLong.takeIf { it > 0 } ?: variant.approxBytes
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
            if (loadedVariant == variant) unloadModel()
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

    suspend fun importModelFromUri(
        context: Context,
        uri: Uri,
        variant: SlmVariant = SlmVariant.QWEN_0_5B
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val targetFile = File(getModelsDir(context), variant.filename)
            val tmpFile = File(getModelsDir(context), "${variant.filename}.tmp")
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
            if (loadedVariant == variant) unloadModel()
            if (targetFile.exists()) targetFile.delete()
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.delete()
                throw IllegalStateException("导入模型失败")
            }
            targetFile
        }
    }

    /**
     * Synchronous single-shot bill recognition using local Qwen2.5 (0.5B or 1.5B Q4_0).
     * Uses KV-cache prefix reuse + compact pipe output + deterministic direction guardrail.
     */
    fun parseBillSync(
        context: Context,
        source: String,
        rawText: String,
        categories: List<CategoryEntity>,
        customHabitPrompt: String = "",
        variant: SlmVariant = SlmVariant.QWEN_0_5B
    ): LocalSlmResult {
        val startMs = System.currentTimeMillis()
        if (!LocalSlmNative.isLibraryLoaded) {
            return LocalSlmResult(ok = false, error = "本地推理库未加载")
        }
        if (!ensureLoadedSync(context, variant)) {
            return LocalSlmResult(ok = false, error = "未找到 ${variant.displayName} 或加载失败，请先下载模型")
        }

        val expenseNames = categories.filter { it.type == RecordType.EXPENSE }.map { it.name }
            .ifEmpty { listOf("餐饮", "交通", "购物", "娱乐", "生活缴费", "医疗", "红包", "转账", "其他支出") }
        val incomeNames = categories.filter { it.type == RecordType.INCOME }.map { it.name }
            .ifEmpty { listOf("工资", "红包", "转账", "退款", "理财收益", "其他收入") }

        val definiteDir = detectDefiniteDirection(rawText)
        val cleanRaw = preprocessRawForSlm(rawText)
        val dirHint = when (definiteDir) {
            RecordType.EXPENSE -> "[支出] "
            RecordType.INCOME -> "[收入] "
            null -> ""
        }
        val habitLine = if (customHabitPrompt.isNotBlank()) {
            "\n偏好：${customHabitPrompt.trim().take(80)}"
        } else {
            ""
        }

        val thinkSkip = if (variant.disableThinking) "<think>\n\n</think>\n" else ""

        // Concise per-category hints dynamically filtered to the user's actual categories
        val hintMap = mapOf(
            "餐饮" to "餐饮(餐馆/外卖/茶饮/咖啡)",
            "交通" to "交通(打车/单车/地铁/加油/机票)",
            "购物" to "购物(网购/超市/服装/数码)",
            "居住" to "居住(水电/燃气/物业/宽带)",
            "娱乐" to "娱乐(电影/游戏/音乐/视频VIP)",
            "医疗" to "医疗(医院/药房/体检)",
            "学习" to "学习(书籍/课程/专栏/培训)",
            "房租" to "房租(租金/房东)"
        )
        val expenseSpec = expenseNames.joinToString("、") { hintMap[it] ?: it }
        val incomeSpec = incomeNames.joinToString("、")

        val shopCat = expenseNames.firstOrNull { it == "购物" } ?: expenseNames.first()
        val funCat = expenseNames.firstOrNull { it == "娱乐" } ?: expenseNames.first()
        val trafficCat = expenseNames.firstOrNull { it == "交通" } ?: expenseNames.first()
        val redPacketIncomeCat = incomeNames.firstOrNull { it == "红包" } ?: incomeNames.first()

        // Static prefix (persisted as disk KV snapshot -> 0 extra cold-start prefill cost!)
        val prefix = buildString {
            append("<|im_start|>system\n")
            append("记账提取器。只输出一行：类型|金额|分类|商户\n")
            append("类型只能是：支出、收入、非账单\n")
            append("支出分类：").append(expenseSpec).append("\n")
            append("收入分类：").append(incomeSpec).append("\n")
            append("要求：分类必须严格从上方括号前的分类名原样选一个，禁止自造词；金额取原文数字。")
            append(habitLine)
            append("<|im_end|>\n")
            append("<|im_start|>user\n[支出] 拼多多 支付29.90元<|im_end|>\n")
            append("<|im_start|>assistant\n").append(thinkSkip).append("支出|29.90|").append(shopCat).append("|拼多多<|im_end|>\n")
            append("<|im_start|>user\n[支出] 淘票票 购票45.00元<|im_end|>\n")
            append("<|im_start|>assistant\n").append(thinkSkip).append("支出|45.00|").append(funCat).append("|淘票票<|im_end|>\n")
            append("<|im_start|>user\n[支出] 地铁出行 扣款4.00元<|im_end|>\n")
            append("<|im_start|>assistant\n").append(thinkSkip).append("支出|4.00|").append(trafficCat).append("|地铁<|im_end|>\n")
            append("<|im_start|>user\n[收入] 收到红包 ¥10.00<|im_end|>\n")
            append("<|im_start|>assistant\n").append(thinkSkip).append("收入|10.00|").append(redPacketIncomeCat).append("|红包<|im_end|>\n")
        }

        // Dynamic per-bill suffix (~20-40 tokens only!)
        val suffix = "<|im_start|>user\n$dirHint$cleanRaw<|im_end|>\n<|im_start|>assistant\n$thinkSkip"

        // Disk-persisted KV cache snapshot path keyed by (variant + prefix hash)
        val kvDir = File(getModelsDir(context), "kvcache").apply { if (!exists()) mkdirs() }
        val kvKey = "${variant.name}_${prefix.hashCode().toUInt().toString(16)}"
        val kvCachePath = File(kvDir, "$kvKey.kvcache").absolutePath

        // Boost thread priority briefly so Snapdragon 8 Gen 2 schedules inference on big cores
        val prevPriority = android.os.Process.getThreadPriority(android.os.Process.myTid())
        val rawGen = try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY)
            LocalSlmNative.nativeInferWithPrefixCache(prefix, suffix, kvCachePath, 28)
        } finally {
            runCatching { android.os.Process.setThreadPriority(prevPriority) }
        }
        resetIdleUnloadTimer()
        val latencyMs = System.currentTimeMillis() - startMs
        val firstLine = rawGen.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()

        if (firstLine.isBlank()) {
            return LocalSlmResult(
                ok = false,
                latencyMs = latencyMs,
                rawOutput = rawGen,
                error = "本地模型未返回结果"
            )
        }

        val parsed = parseCompactPipeOutput(firstLine, expenseNames, incomeNames, latencyMs)
        return applyDirectionGuardrail(parsed, definiteDir, rawText, expenseNames, incomeNames)
    }

    /**
     * Deterministic direction detector for unambiguous WeChat/Alipay payment cues.
     * Prevents small Q4_0 models from flipping 支出/收入 on clear transfers, red packets, or payments.
     */
    internal fun detectDefiniteDirection(rawText: String): RecordType? {
        val text = rawText.trim()
        val lower = text.lowercase()

        // High-confidence EXPENSE signals
        val isExplicitOutgoing =
            text.contains("微信转账转出") ||
                text.contains("你发起了一笔转账") ||
                text.contains("你向") ||
                text.contains("发出的红包") ||
                text.contains("发出红包") ||
                text.contains("付款成功") ||
                text.contains("支付成功") ||
                text.contains("微信支付凭证") ||
                text.contains("扣款成功") ||
                text.contains("消费成功") ||
                text.contains("你有一笔支出") ||
                text.contains("付款给") ||
                text.contains("已付款") ||
                text.contains("免密支付") ||
                text.contains("扫二维码付款") ||
                (lower.contains("issend=1") && (text.contains("转账") || text.contains("红包")))

        // High-confidence INCOME signals
        val isExplicitIncoming =
            text.contains("微信转账已收款") ||
                text.contains("你已收款") ||
                text.contains("已存入零钱") ||
                text.contains("收款到账") ||
                text.contains("收到一笔转账") ||
                text.contains("收到转账") ||
                text.contains("收到红包") ||
                text.contains("收到了你的红包") == false && text.contains("领取了红包") && lower.contains("issend=0") ||
                text.contains("二维码收款") ||
                text.contains("扫码收款") ||
                text.contains("退款成功") ||
                text.contains("退款到账") ||
                text.contains("已退回") ||
                text.contains("收入") && text.contains("到账")

        return when {
            isExplicitOutgoing && !isExplicitIncoming -> RecordType.EXPENSE
            isExplicitIncoming && !isExplicitOutgoing -> RecordType.INCOME
            else -> null
        }
    }

    private fun applyDirectionGuardrail(
        result: LocalSlmResult,
        definiteDir: RecordType?,
        rawText: String,
        expenseNames: List<String>,
        incomeNames: List<String>
    ): LocalSlmResult {
        if (!result.ok || !result.isBill || definiteDir == null || result.recordType == definiteDir) {
            return result
        }
        val allowed = if (definiteDir == RecordType.EXPENSE) expenseNames else incomeNames
        val remappedCat = when {
            result.category in allowed -> result.category
            rawText.contains("红包") -> allowed.firstOrNull { it.contains("红包") }
            rawText.contains("转账") -> allowed.firstOrNull { it.contains("转账") }
            rawText.contains("退款") || rawText.contains("退回") -> allowed.firstOrNull { it.contains("退款") }
            else -> null
        } ?: if (definiteDir == RecordType.EXPENSE) "其他支出" else "其他收入"

        return result.copy(
            recordType = definiteDir,
            category = remappedCat
        )
    }

    private fun parseCompactPipeOutput(
        line: String,
        expenseNames: List<String>,
        incomeNames: List<String>,
        latencyMs: Long
    ): LocalSlmResult {
        // Fallback to JSON parser if model still emitted JSON
        if (line.startsWith("{")) {
            return parseSlmJson(line, expenseNames, incomeNames, latencyMs)
        }

        val parts = line.split('|', '｜').map { it.trim() }
        if (parts.size < 2) {
            return LocalSlmResult(
                ok = false,
                latencyMs = latencyMs,
                rawOutput = line,
                error = "输出格式无法解析: $line"
            )
        }

        val typeToken = parts[0].uppercase()
        if (typeToken.contains("非账单") || typeToken.contains("FALSE") || typeToken.contains("IGNORE")) {
            return LocalSlmResult(
                ok = true,
                isBill = false,
                latencyMs = latencyMs,
                rawOutput = line
            )
        }
        val recordType = if (typeToken.contains("收入") || typeToken.contains("INCOME")) {
            RecordType.INCOME
        } else {
            RecordType.EXPENSE
        }

        val amtStr = parts.getOrNull(1)
            ?.replace("¥", "")
            ?.replace("￥", "")
            ?.replace("元", "")
            ?.replace(",", "")
            ?.trim()
            .orEmpty()
        val amtDouble = amtStr.toDoubleOrNull() ?: 0.0
        val amountCents = if (amtDouble > 0.0) (amtDouble * 100.0).roundToLong() else null

        val rawCategory = parts.getOrNull(2).orEmpty().trim()
        val allowed = if (recordType == RecordType.EXPENSE) expenseNames else incomeNames
        val matchedCategory = allowed.firstOrNull { it == rawCategory }
            ?: allowed.firstOrNull { rawCategory.contains(it) || it.contains(rawCategory) }
            ?: if (recordType == RecordType.EXPENSE) "其他支出" else "其他收入"

        val note = parts.getOrNull(3).orEmpty().trim().take(20)

        return LocalSlmResult(
            ok = true,
            isBill = true,
            recordType = recordType,
            amountCents = amountCents,
            category = matchedCategory,
            note = note,
            latencyMs = latencyMs,
            rawOutput = line
        )
    }

    /**
     * Unified entry point that dispatches to whichever local AI model the user selected:
     * - Plan A: Lightweight on-device BGE semantic classifier (~20ms, learns from user history)
     * - Plan B: Qwen2.5-0.5B-Instruct Q4_0 GGUF via llama.cpp (KleidiAI + i8mm, ~1s)
     * - Plan C: Qwen2.5-1.5B-Instruct Q4_0 GGUF via llama.cpp (KleidiAI + i8mm, higher accuracy)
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
                BgeOnlineClassifier.classifySync(context, source, rawText, categories)
            }
            com.lspledger.app.data.LocalAiBackend.PLAN_C_SLM -> {
                parseBillSync(context, source, rawText, categories, customHabitPrompt, SlmVariant.QWEN_0_5B)
            }
            com.lspledger.app.data.LocalAiBackend.PLAN_D_QWEN_1_5B -> {
                parseBillSync(context, source, rawText, categories, customHabitPrompt, SlmVariant.QWEN_1_5B)
            }
        }
    }

    fun isSelectedBackendReady(context: Context): Boolean {
        val backend = com.lspledger.app.data.AppPreferences(context).getLocalAiBackend()
        return when (backend) {
            com.lspledger.app.data.LocalAiBackend.PLAN_B_SEMANTIC -> true
            com.lspledger.app.data.LocalAiBackend.PLAN_C_SLM -> isModelAvailable(context, SlmVariant.QWEN_0_5B)
            com.lspledger.app.data.LocalAiBackend.PLAN_D_QWEN_1_5B -> isModelAvailable(context, SlmVariant.QWEN_1_5B)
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
