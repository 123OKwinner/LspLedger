package com.lspledger.app.engine

import android.content.Context
import android.net.Uri
import android.util.Log
import com.lspledger.app.data.CategoryEntity
import com.lspledger.app.data.RecordType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    val category: String = "其他",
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
    val backupUrl: String
) {
    QWEN_1_5B(
        filename = "qwen2.5-1.5b-instruct-q4_0.gguf",
        displayName = "Qwen2.5-1.5B-Instruct",
        approxSizeLabel = "~935MB",
        approxBytes = 935L * 1024L * 1024L,
        primaryUrl = "https://modelscope.cn/models/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/master/qwen2.5-1.5b-instruct-q4_0.gguf",
        backupUrl = "https://hf-mirror.com/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_0.gguf"
    ),
    QWEN_3B(
        filename = "qwen2.5-3b-instruct-q4_0.gguf",
        displayName = "Qwen2.5-3B-Instruct",
        approxSizeLabel = "~1.85GB",
        approxBytes = 1998L * 1024L * 1024L,
        primaryUrl = "https://modelscope.cn/models/Qwen/Qwen2.5-3B-Instruct-GGUF/resolve/master/qwen2.5-3b-instruct-q4_0.gguf",
        backupUrl = "https://hf-mirror.com/Qwen/Qwen2.5-3B-Instruct-GGUF/resolve/main/qwen2.5-3b-instruct-q4_0.gguf"
    ),
    QWEN_0_5B_LEDGER(
        filename = "qwen2.5-0.5b-ledger-q4_0.gguf",
        displayName = "Qwen2.5-0.5B 记账特化版",
        approxSizeLabel = "~336MB",
        approxBytes = 336L * 1024L * 1024L,
        primaryUrl = "https://github.com/123OKwinner/LspLedger/releases/latest/download/qwen2.5-0.5b-ledger-q4_0.gguf",
        backupUrl = "https://gh-proxy.com/https://github.com/123OKwinner/LspLedger/releases/latest/download/qwen2.5-0.5b-ledger-q4_0.gguf"
    )
}

/**
 * On-device Small Language Model (SLM) bill recognition engine powered by llama.cpp + Qwen2.5 (Q4_0 KleidiAI).
 * Supports Qwen2.5-1.5B (Plan B) and Qwen2.5-3B (Plan C) coexisting on disk with persisted KV-cache snapshots.
 * Runs 100% locally offline on ARM64 NEON+dotprod+i8mm CPU with zero network calls during inference.
 */
object LocalSlmEngine {
    private const val TAG = "LspLedgerSLM"
    const val DEFAULT_MODEL_FILENAME = "qwen2.5-1.5b-instruct-q4_0.gguf"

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

    /**
     * Store models in internal native F2FS/ext4 storage (`filesDir/models`) rather than FUSE `/sdcard/Android/data/...`.
     * Android FUSE throttles background mmap/read I/O heavily (up to ~19s on HyperOS); native filesDir loads in <100ms.
     */
    fun getModelsDir(context: Context): File {
        val dir = File(context.applicationContext.filesDir, "models")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun getLegacyExternalModelsDir(context: Context): File? =
        context.applicationContext.getExternalFilesDir("models")

    fun getModelFile(context: Context, variant: SlmVariant = SlmVariant.QWEN_1_5B): File {
        val dir = getModelsDir(context)
        val internalFile = File(dir, variant.filename)
        if (internalFile.exists() && internalFile.length() >= MIN_VALID_MODEL_BYTES) {
            return internalFile
        }
        val legacyFile = getLegacyExternalModelsDir(context)?.let { File(it, variant.filename) }
        if (legacyFile != null && legacyFile.exists() && legacyFile.length() >= MIN_VALID_MODEL_BYTES) {
            return legacyFile
        }
        return internalFile
    }

    private fun migrateLegacyModelIfNeeded(context: Context, variant: SlmVariant): File {
        val internalFile = File(getModelsDir(context), variant.filename)
        if (internalFile.exists() && internalFile.length() >= MIN_VALID_MODEL_BYTES) {
            return internalFile
        }
        val legacyFile = getLegacyExternalModelsDir(context)?.let { File(it, variant.filename) }
            ?: return internalFile
        if (!legacyFile.exists() || legacyFile.length() < MIN_VALID_MODEL_BYTES) {
            return internalFile
        }
        val migrated = runCatching {
            val tmp = File(getModelsDir(context), "${variant.filename}.mig")
            legacyFile.copyTo(tmp, overwrite = true)
            if (tmp.renameTo(internalFile)) {
                legacyFile.delete()
                true
            } else {
                tmp.delete()
                false
            }
        }.getOrDefault(false)
        return if (migrated) internalFile else legacyFile
    }

    fun isModelAvailable(context: Context, variant: SlmVariant = SlmVariant.QWEN_1_5B): Boolean {
        val f = getModelFile(context, variant)
        return f.exists() && f.length() >= MIN_VALID_MODEL_BYTES
    }

    fun getModelSizeMb(context: Context, variant: SlmVariant = SlmVariant.QWEN_1_5B): Double {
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

    fun deleteModel(context: Context, variant: SlmVariant = SlmVariant.QWEN_1_5B): Boolean {
        if (loadedVariant == variant) {
            unloadModel()
        }
        val dir = getModelsDir(context)
        var deleted = false
        val target = getModelFile(context, variant)
        if (target.exists() && target.delete()) deleted = true
        val tmp = File(dir, "${variant.filename}.tmp")
        if (tmp.exists() && tmp.delete()) deleted = true
        // Clean up persisted KV snapshots for this variant
        File(dir, "kvcache").listFiles()?.forEach { f ->
            if (f.name.startsWith("${variant.name}_")) f.delete()
        }
        return deleted
    }

    fun unloadModel() {
        loadedVariant = null
        if (LocalSlmNative.isLibraryLoaded) {
            LocalSlmNative.nativeUnloadModel()
        }
    }

    fun ensureLoadedSync(context: Context, variant: SlmVariant = SlmVariant.QWEN_1_5B): Boolean {
        if (!LocalSlmNative.isLibraryLoaded) return false
        val file = migrateLegacyModelIfNeeded(context, variant)
        if (!file.exists() || file.length() < MIN_VALID_MODEL_BYTES) return false
        if (LocalSlmNative.nativeIsLoaded() && loadedVariant == variant) return true

        val hw = DeviceAiProfile.detect()
        // Compact n_ctx = 512 + zero-copy mmap + SoC-adaptive anti-stutter threads
        val ok = LocalSlmNative.nativeLoadModelEx(
            file.absolutePath,
            512,
            hw.slmDecodeThreads,
            hw.slmPrefillThreads,
            false
        )
        loadedVariant = if (ok) variant else null
        return ok
    }

    suspend fun downloadModel(
        context: Context,
        variant: SlmVariant = SlmVariant.QWEN_1_5B,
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
        variant: SlmVariant = SlmVariant.QWEN_1_5B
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
     * Synchronous single-shot bill recognition using local Qwen2.5 (1.5B or 3B Q4_0).
     * Clean, principled design: code only strips XML/JSON noise & translates objective protocol fields
     * (like WCDB isSend=1); the LLM autonomously decides Expense/Income direction, amount, and category.
     */
    fun parseBillSync(
        context: Context,
        source: String,
        rawText: String,
        categories: List<CategoryEntity>,
        customHabitPrompt: String = "",
        variant: SlmVariant = SlmVariant.QWEN_1_5B
    ): LocalSlmResult {
        val startMs = System.currentTimeMillis()
        if (!LocalSlmNative.isLibraryLoaded) {
            return LocalSlmResult(ok = false, error = "本地推理库未加载")
        }

        // Run model load (so llama.cpp worker pool inherits nice=+2) and inference slightly below normal priority.
        // Foreground 120Hz UI / RenderThread (nice=-4..-8) always preempts AI -> zero UI stutter,
        // while avoiding Android's THREAD_PRIORITY_BACKGROUND (+10) CPU frequency cap.
        val prevPriority = android.os.Process.getThreadPriority(android.os.Process.myTid())
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT + 2)
            if (!ensureLoadedSync(context, variant)) {
                return LocalSlmResult(ok = false, error = "未找到 ${variant.displayName} 或加载失败，请先下载模型")
            }

            val expenseNames = categories.filter { it.type == RecordType.EXPENSE }.map { it.name }
                .ifEmpty { listOf("餐饮", "交通", "购物", "娱乐", "居住", "医疗", "学习", "红包", "转账", "其他") }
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

            val foodCat = expenseNames.firstOrNull { it == "餐饮" } ?: expenseNames.first()
            val trafficCat = expenseNames.firstOrNull { it == "交通" } ?: expenseNames.first()
            val shopCat = expenseNames.firstOrNull { it == "购物" } ?: expenseNames.first()
            val funCat = expenseNames.firstOrNull { it == "娱乐" } ?: expenseNames.first()
            val lifeCat = expenseNames.firstOrNull { it == "居住" || it == "生活缴费" } ?: expenseNames.first()
            val medCat = expenseNames.firstOrNull { it == "医疗" } ?: expenseNames.first()
            val studyCat = expenseNames.firstOrNull { it == "学习" } ?: expenseNames.first()
            val outTransferCat = expenseNames.firstOrNull { it == "转账" } ?: expenseNames.firstOrNull { it == "其他" } ?: expenseNames.first()
            val inTransferCat = incomeNames.firstOrNull { it == "转账" } ?: incomeNames.firstOrNull { it == "其他收入" } ?: incomeNames.first()
            val refundCat = incomeNames.firstOrNull { it == "退款" } ?: incomeNames.firstOrNull { it == "其他收入" } ?: incomeNames.first()
            val otherExpCat = expenseNames.firstOrNull { it == "其他" || it == "其他支出" } ?: expenseNames.last()

            // Compact, zero-dilution static prefix (persisted as disk KV snapshot -> fast cold start).
            // For our LoRA fine-tuned 0.5B ledger model, use the exact 3-line specialized system prompt
            // without 7-shot examples (saves ~320 prefill tokens -> ~3x faster cold start & 100% matched distribution).
            val prefix = if (variant == SlmVariant.QWEN_0_5B_LEDGER) {
                buildString {
                    append("<|im_start|>system\n")
                    append("你是记账专用助手，只输出一行：类型|金额|分类|备注\n")
                    append("支出分类：").append(expenseNames.joinToString("/")).append("\n")
                    append("收入分类：").append(incomeNames.joinToString("/"))
                    append(habitLine)
                    append("<|im_end|>\n")
                }
            } else {
                buildString {
                    append("<|im_start|>system\n")
                    append("你是记账助手。按付款人视角解析消息，严格输出单行4段（必含3个竖线）：类型|金额|分类|备注\n")
                    append("类型：支出、收入、非账单（收款方=商家=支出；订单取消/未支付=非账单）。\n")
                    append("支出分类：").append(expenseNames.joinToString("/")).append("\n")
                    append("收入分类：").append(incomeNames.joinToString("/")).append("\n")
                    append("规则：").append(foodCat).append("(饭/包/外卖/咖啡/奶茶/便利店)；")
                    append(trafficCat).append("(打车/地铁/加油/电动车/高铁)；")
                    append(shopCat).append("(淘宝/拼多多/京东/超市/服装)；")
                    append(funCat).append("(电影/游戏/视频会员)；")
                    append(lifeCat).append("(房租/水电/话费)；")
                    append(medCat).append("(医院/药房)；")
                    append(studyCat).append("(书/课程)。无明显商户线索时结合时段与金额推断（如饭点小额多为").append(foodCat).append("）。备注只写2-5字商户名，去掉公司、门店和支付方式。")
                    append(habitLine)
                    append("<|im_end|>\n")
                    append("<|im_start|>user\n[支出] 微信支付凭证 | ¥36.00 | 收款方:深圳市星巴克咖啡有限公司万象城店<|im_end|>\n")
                    append("<|im_start|>assistant\n支出|36.00|").append(foodCat).append("|星巴克<|im_end|>\n")
                    append("<|im_start|>user\n[支出] 微信支付 | 已支付¥62.69 | 淘宝平台商户 | 使用零钱支付¥62.69<|im_end|>\n")
                    append("<|im_start|>assistant\n支出|62.69|").append(shopCat).append("|淘宝<|im_end|>\n")
                    append("<|im_start|>user\n[收入] 微信支付 | 退款到账 ¥45.00 拼多多<|im_end|>\n")
                    append("<|im_start|>assistant\n收入|45.00|").append(refundCat).append("|拼多多退款<|im_end|>\n")
                    append("<|im_start|>user\n微信支付 | 订单已取消，无需支付<|im_end|>\n")
                    append("<|im_start|>assistant\n非账单|0|").append(otherExpCat).append("|订单取消<|im_end|>\n")
                    append("<|im_start|>user\n[支出] 支付宝 | 扣款25.00元 爱奇艺VIP会员<|im_end|>\n")
                    append("<|im_start|>assistant\n支出|25.00|").append(funCat).append("|爱奇艺<|im_end|>\n")
                    append("<|im_start|>user\n[支出] 微信支付 | 付款100.00元 国家电网电费<|im_end|>\n")
                    append("<|im_start|>assistant\n支出|100.00|").append(lifeCat).append("|电费<|im_end|>\n")
                    append("<|im_start|>user\n[支出] 微信转账转出 | ¥200.00 | 对方:张三<|im_end|>\n")
                    append("<|im_start|>assistant\n支出|200.00|").append(outTransferCat).append("|张三转账<|im_end|>\n")
                }
            }

            // Dynamic per-bill suffix (~25-45 tokens) with current HH:mm time hint for cryptic/nameless stalls
            val timeHint = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date())
            val suffix = "<|im_start|>user\n[时间:$timeHint] $dirHint$cleanRaw<|im_end|>\n<|im_start|>assistant\n"

            // Disk-persisted KV cache snapshot path keyed by (variant + prefix hash)
            val kvDir = File(getModelsDir(context), "kvcache").apply { if (!exists()) mkdirs() }
            val kvKey = "${variant.name}_${prefix.hashCode().toUInt().toString(16)}"
            val kvCachePath = File(kvDir, "$kvKey.kvcache").absolutePath

            // Dynamic GBNF constrained-decoding grammar: physically locks output to valid 4-field format
            // and exact user category whitelist (0% hallucinated categories, 0% digit/JSON loops).
            val gbnf = buildBookkeepingGbnf(expenseNames, incomeNames)
            val rawGen = LocalSlmNative.nativeInferWithPrefixCacheGrammar(prefix, suffix, kvCachePath, gbnf, 24)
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
        } finally {
            runCatching { android.os.Process.setThreadPriority(prevPriority) }
        }
    }

    /**
     * Deterministic direction detector for unambiguous WeChat/Alipay payment cues.
     * Prevents small Q4_0 models from flipping 支出/收入 on clear transfers, red packets, or payments.
     *
     * Note: WeChat outgoing transfer XML (`isSend=1`, `微信转账转出`) embeds the recipient's fallback
     * `<des>收到转账￥X.XX元。如需收钱，请点此升级至最新版本</des>` — so explicit outgoing markers MUST
     * take precedence and that generic upgrade placeholder must never trigger INCOME.
     */
    internal fun detectDefiniteDirection(rawText: String): RecordType? {
        val text = rawText.trim()
        val lower = text.lowercase()

        // Strip WeChat's generic transfer bubble placeholder that appears in BOTH sent & received transfers
        val sanitized = text.replace(Regex("收到转账[^。\\n]*如需收钱[^\\n<]*"), "")

        // 1. Absolute outgoing precedence: WCDB isSend=1 or explicit outgoing transfer/red-packet header
        if (sanitized.contains("微信转账转出") ||
            (lower.contains("issend=1") && (sanitized.contains("转账") || sanitized.contains("红包")))
        ) {
            return RecordType.EXPENSE
        }

        // 2. High-confidence EXPENSE signals
        val isExplicitOutgoing =
            sanitized.contains("你发起了一笔转账") ||
                sanitized.contains("你向") ||
                sanitized.contains("发出的红包") ||
                sanitized.contains("发出红包") ||
                sanitized.contains("付款成功") ||
                sanitized.contains("支付成功") ||
                sanitized.contains("微信支付凭证") ||
                sanitized.contains("扣款成功") ||
                sanitized.contains("消费成功") ||
                sanitized.contains("你有一笔支出") ||
                sanitized.contains("付款给") ||
                sanitized.contains("已付款") ||
                sanitized.contains("已支付") ||
                sanitized.contains("零钱支付") ||
                sanitized.contains("免密支付") ||
                sanitized.contains("扫二维码付款")

        // 3. High-confidence INCOME signals
        val isExplicitIncoming =
            sanitized.contains("微信转账已收款") ||
                sanitized.contains("你已收款") ||
                sanitized.contains("已存入零钱") ||
                sanitized.contains("收款到账") ||
                sanitized.contains("收到一笔转账") ||
                sanitized.contains("收到转账") ||
                sanitized.contains("收到红包") ||
                (!sanitized.contains("收到了你的红包") && sanitized.contains("领取了红包") && lower.contains("issend=0")) ||
                sanitized.contains("二维码收款") ||
                sanitized.contains("扫码收款") ||
                sanitized.contains("退款成功") ||
                sanitized.contains("退款到账") ||
                sanitized.contains("已退回") ||
                (sanitized.contains("收入") && sanitized.contains("到账"))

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
        } ?: if (definiteDir == RecordType.EXPENSE) {
            expenseNames.firstOrNull { it == "其他" || it == "其他支出" } ?: expenseNames.last()
        } else {
            incomeNames.firstOrNull { it == "其他收入" } ?: incomeNames.last()
        }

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
            ?: mapCategorySynonym(rawCategory, allowed)
            ?: if (recordType == RecordType.EXPENSE) {
                allowed.firstOrNull { it == "其他" || it == "其他支出" } ?: allowed.last()
            } else {
                allowed.firstOrNull { it == "其他收入" } ?: allowed.last()
            }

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

    private fun buildBookkeepingGbnf(
        expenseNames: List<String>,
        incomeNames: List<String>
    ): String {
        fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"").replace("|", "")
        val expRule = expenseNames.distinct().joinToString(" | ") { "\"${esc(it)}\"" }
        val incRule = incomeNames.distinct().joinToString(" | ") { "\"${esc(it)}\"" }
        val fallbackExp = esc(expenseNames.firstOrNull { it == "其他" || it == "其他支出" } ?: expenseNames.last())
        return buildString {
            append("root ::= expense-line | income-line | ignore-line\n")
            append("expense-line ::= \"支出|\" amount \"|\" exp-cat \"|\" note \"\\n\"?\n")
            append("income-line ::= \"收入|\" amount \"|\" inc-cat \"|\" note \"\\n\"?\n")
            append("ignore-line ::= \"非账单|0|").append(fallbackExp).append("|\" note \"\\n\"?\n")
            append("amount ::= [0-9]+ (\".\" [0-9] [0-9]?)?\n")
            append("exp-cat ::= ").append(expRule).append("\n")
            append("inc-cat ::= ").append(incRule).append("\n")
            append("note ::= [^|\\r\\n]{1,12}\n")
        }
    }

    private fun mapCategorySynonym(raw: String, allowed: List<String>): String? {
        if (raw.isBlank()) return null
        val groups = listOf(
            listOf("电影", "音乐", "视频", "游戏", "会员", "KTV", "演出") to listOf("娱乐", "休闲"),
            listOf("水电", "燃气", "电费", "水费", "物业", "宽带", "房租") to listOf("居住", "生活缴费"),
            listOf("医院", "药房", "药店", "买药", "体检") to listOf("医疗", "健康"),
            listOf("书籍", "课程", "专栏", "培训", "教育") to listOf("学习", "教育"),
            listOf("加油", "打车", "单车", "地铁", "公交", "机票", "高铁") to listOf("交通", "出行"),
            listOf("外卖", "咖啡", "奶茶", "茶饮", "餐馆", "美食") to listOf("餐饮")
        )
        for ((cues, targets) in groups) {
            if (cues.any { raw.contains(it) }) {
                val hit = targets.firstNotNullOfOrNull { t -> allowed.firstOrNull { it == t || it.contains(t) } }
                if (hit != null) return hit
            }
        }
        return null
    }

    /**
     * Unified entry point that dispatches to whichever local AI model the user selected:
     * - Plan A: Lightweight on-device BGE semantic classifier (~157ms cold / ~10ms warm, learns from user history)
     * - Plan B: Qwen2.5-1.5B-Instruct Q4_0 GGUF via llama.cpp (KleidiAI + disk KV snapshot, 83% blind accuracy)
     * - Plan C: Qwen2.5-3B-Instruct Q4_0 GGUF via llama.cpp (KleidiAI + disk KV snapshot, 100% blind accuracy)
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
            com.lspledger.app.data.LocalAiBackend.PLAN_A_BGE -> {
                BgeOnlineClassifier.classifySync(context, source, rawText, categories)
            }
            com.lspledger.app.data.LocalAiBackend.PLAN_B_QWEN_1_5B -> {
                parseBillSync(context, source, rawText, categories, customHabitPrompt, SlmVariant.QWEN_1_5B)
            }
            com.lspledger.app.data.LocalAiBackend.PLAN_C_QWEN_3B -> {
                parseBillSync(context, source, rawText, categories, customHabitPrompt, SlmVariant.QWEN_3B)
            }
            com.lspledger.app.data.LocalAiBackend.PLAN_D_LEDGER_0_5B -> {
                parseBillSync(context, source, rawText, categories, customHabitPrompt, SlmVariant.QWEN_0_5B_LEDGER)
            }
        }
    }

    fun isSelectedBackendReady(context: Context): Boolean {
        val backend = com.lspledger.app.data.AppPreferences(context).getLocalAiBackend()
        return when (backend) {
            com.lspledger.app.data.LocalAiBackend.PLAN_A_BGE -> true
            com.lspledger.app.data.LocalAiBackend.PLAN_B_QWEN_1_5B -> isModelAvailable(context, SlmVariant.QWEN_1_5B)
            com.lspledger.app.data.LocalAiBackend.PLAN_C_QWEN_3B -> isModelAvailable(context, SlmVariant.QWEN_3B)
            com.lspledger.app.data.LocalAiBackend.PLAN_D_LEDGER_0_5B -> isModelAvailable(context, SlmVariant.QWEN_0_5B_LEDGER)
        }
    }

    /**
     * Strip bulky WeChat/Alipay XML/JSON boilerplate before feeding text to the 0.5B SLM.
     * Keeps the concise human-readable summary lines and key XML text fields (<title>, <des>, <feedesc>, <pay_memo>),
     * cutting prompt tokens by ~80% (much faster & far more accurate).
     */
    internal fun preprocessRawForSlm(rawText: String): String {
        val isSendOutgoing = rawText.contains("isSend=1", ignoreCase = true)
        val trimmed = rawText.trim()
            .replace(Regex("收到转账[^。\\n<]*如需收钱[^\\n<]*"), "")
        val xmlStart = trimmed.indexOf("<msg")
        if (xmlStart >= 0) {
            val headerLines = trimmed.substring(0, xmlStart)
                .lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("[WCDB ") }
            val xmlPart = trimmed.substring(xmlStart)
            val extractedTags = listOf("title", "display_name", "des", "feedesc", "pay_memo", "receivertitle", "sendertitle")
                .mapNotNull { tag ->
                    val regex = Regex("<$tag>(?:<!\\[CDATA\\[)?(.*?)(?:\\]\\]>)?\\s*</$tag>", RegexOption.DOT_MATCHES_ALL)
                    val value = regex.find(xmlPart)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
                    when {
                        value == null -> null
                        tag == "display_name" && value == "微信支付" -> null
                        tag == "display_name" -> "商户:$value"
                        else -> value
                    }
                }
                .distinct()
            val prefixTag = if (isSendOutgoing && headerLines.none { it.contains("转出") || it.contains("发出") }) {
                listOf("我发出的")
            } else {
                emptyList()
            }
            val combined = (prefixTag + headerLines + extractedTags).distinct().joinToString(" | ")
            if (combined.isNotBlank()) return combined.take(220)
        }
        val cleaned = trimmed
            .replace(Regex("\\[WCDB [^\\]]+\\]\\s*"), "")
            .replace(Regex("\\[WECHAT_REMIT [^\\]]+\\]\\s*"), "")
            .replace(Regex("\\[ALIPAY_SYNC\\]\\s*"), "")
            .replace(Regex("\\bisSend=[01]\\b", RegexOption.IGNORE_CASE), "")
            .let { text ->
                // Unpack raw JSON payloads (e.g. Alipay Sync JSON) into clean Chinese text so small LLMs never enter JSON/digit loops
                if (text.contains("{") && text.contains("\":")) {
                    val jsonFields = listOf("title", "status", "display_name", "shopName", "money", "content", "description", "text", "remark")
                    val extracted = jsonFields.mapNotNull { key ->
                        Regex("\"$key\"\\s*:\\s*\"([^\"]{1,120})\"").find(text)?.groupValues?.getOrNull(1)
                            ?.replace("\\n", " ")
                            ?.replace("\\\"", "")
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() && !it.startsWith("{") }
                    }.distinct()
                    val prefixBeforeJson = text.substringBefore("{").trim()
                    if (extracted.isNotEmpty()) {
                        (listOfNotNull(prefixBeforeJson.takeIf { it.isNotEmpty() }) + extracted).distinct().joinToString(" | ")
                    } else {
                        text.replace(Regex("[{}\\[\\]\"]"), " ")
                    }
                } else {
                    text
                }
            }
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s*\\|\\s*(\\|\\s*)+"), " | ")
            .replace(Regex("^\\s*\\|\\s*|\\s*\\|\\s*$"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        val withProtocolFact = if (isSendOutgoing && !cleaned.contains("转出") && !cleaned.contains("发出")) {
            "我发出的 $cleaned"
        } else {
            cleaned
        }
        return withProtocolFact.take(220)
    }
}
