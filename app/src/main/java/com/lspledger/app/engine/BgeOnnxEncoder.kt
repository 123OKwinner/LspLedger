package com.lspledger.app.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.LongBuffer
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * On-device BAAI/bge-base-zh-v1.5 (INT8 ONNX, 768-dim Chinese semantic embeddings) encoder.
 * Runs 100% offline via ONNX Runtime ARM64 CPU with 2-minute idle auto-unload.
 */
object BgeOnnxEncoder {
    private const val TAG = "LspLedgerBGE"
    const val EMBEDDING_DIM = 768
    const val MODEL_FILENAME = "bge-base-zh-v1.5-int8.onnx"
    const val VOCAB_FILENAME = "bge-vocab.txt"
    const val DISPLAY_NAME = "bge-base-zh-v1.5 (INT8 ONNX, ~102MB)"

    private const val PRIMARY_MODEL_URL =
        "https://modelscope.cn/models/Xenova/bge-base-zh-v1.5/resolve/master/onnx/model_quantized.onnx"
    private const val BACKUP_MODEL_URL =
        "https://hf-mirror.com/Xenova/bge-base-zh-v1.5/resolve/main/onnx/model_quantized.onnx"
    private const val PRIMARY_VOCAB_URL =
        "https://modelscope.cn/models/Xenova/bge-base-zh-v1.5/resolve/master/vocab.txt"
    private const val BACKUP_VOCAB_URL =
        "https://hf-mirror.com/Xenova/bge-base-zh-v1.5/resolve/main/vocab.txt"

    private const val MIN_VALID_ONNX_BYTES = 20L * 1024L * 1024L
    private const val IDLE_UNLOAD_SECONDS = 120L

    private val lock = Any()
    private val cancelDownloadFlag = AtomicBoolean(false)
    private val idleScheduler = Executors.newSingleThreadScheduledExecutor()
    @Volatile
    private var idleFuture: ScheduledFuture<*>? = null

    @Volatile
    private var ortEnv: OrtEnvironment? = null
    @Volatile
    private var ortSession: OrtSession? = null
    @Volatile
    private var tokenizer: ChineseWordPieceTokenizer? = null

    fun getBgeDir(context: Context): File {
        val dir = File(LocalSlmEngine.getModelsDir(context), "bge")
        if (!dir.exists()) dir.mkdirs()
        // One-time transparent migration from legacy FUSE external storage if present
        val legacyDir = context.applicationContext.getExternalFilesDir("models")?.let { File(it, "bge") }
        if (legacyDir != null && legacyDir.exists() && !File(dir, MODEL_FILENAME).exists()) {
            legacyDir.listFiles()?.forEach { src ->
                if (src.isFile) {
                    val dst = File(dir, src.name)
                    runCatching {
                        src.copyTo(dst, overwrite = true)
                        src.delete()
                    }
                }
            }
        }
        return dir
    }

    fun getModelFile(context: Context): File = File(getBgeDir(context), MODEL_FILENAME)
    fun getVocabFile(context: Context): File = File(getBgeDir(context), VOCAB_FILENAME)

    fun isModelAvailable(context: Context): Boolean {
        val m = getModelFile(context)
        val v = getVocabFile(context)
        return m.exists() && m.length() >= MIN_VALID_ONNX_BYTES && v.exists() && v.length() > 10_000L
    }

    fun getModelSizeMb(context: Context): Double {
        val m = getModelFile(context)
        return if (m.exists()) m.length() / (1024.0 * 1024.0) else 0.0
    }

    fun isLoadedInMemory(): Boolean = ortSession != null && tokenizer != null

    fun cancelDownload() {
        cancelDownloadFlag.set(true)
    }

    fun unloadModel() {
        synchronized(lock) {
            idleFuture?.cancel(false)
            idleFuture = null
            runCatching { ortSession?.close() }
            ortSession = null
            tokenizer = null
            Log.i(TAG, "BGE ONNX session unloaded")
        }
    }

    fun deleteModel(context: Context) {
        unloadModel()
        getBgeDir(context).listFiles()?.forEach { it.delete() }
    }

    fun ensureLoadedSync(context: Context): Boolean {
        if (!isModelAvailable(context)) return false
        synchronized(lock) {
            if (ortSession != null && tokenizer != null) return true
            return try {
                val env = ortEnv ?: OrtEnvironment.getEnvironment().also { ortEnv = it }
                val optModelFile = File(getBgeDir(context), "bge-base-zh-v1.5-int8.ort.onnx")
                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(DeviceAiProfile.detect().bgeThreads)
                    if (optModelFile.exists() && optModelFile.length() > MIN_VALID_ONNX_BYTES) {
                        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
                    } else {
                        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                        setOptimizedModelFilePath(optModelFile.absolutePath)
                    }
                }
                val loadPath = if (optModelFile.exists() && optModelFile.length() > MIN_VALID_ONNX_BYTES) {
                    optModelFile.absolutePath
                } else {
                    getModelFile(context).absolutePath
                }
                val session = env.createSession(loadPath, opts)
                val tok = ChineseWordPieceTokenizer(getVocabFile(context))
                ortSession = session
                tokenizer = tok
                Log.i(TAG, "bge-base-zh-v1.5 ONNX loaded successfully")
                true
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to load BGE ONNX: ${t.message}")
                unloadModel()
                false
            }
        }
    }

    /**
     * Encode Chinese text into a 768-dim L2-normalized semantic vector (CLS pooling).
     */
    fun encodeSync(context: Context, text: String): FloatArray? {
        if (!ensureLoadedSync(context)) return null
        val env = ortEnv ?: return null
        val session = ortSession ?: return null
        val tok = tokenizer ?: return null

        val encoded = tok.encode(text, maxLength = 96)
        val seqLen = encoded.inputIds.size.toLong()
        val shape = longArrayOf(1L, seqLen)

        return synchronized(lock) {
            var tIds: OnnxTensor? = null
            var tMask: OnnxTensor? = null
            var tTypes: OnnxTensor? = null
            var result: OrtSession.Result? = null
            try {
                tIds = OnnxTensor.createTensor(env, LongBuffer.wrap(encoded.inputIds), shape)
                tMask = OnnxTensor.createTensor(env, LongBuffer.wrap(encoded.attentionMask), shape)
                tTypes = OnnxTensor.createTensor(env, LongBuffer.wrap(encoded.tokenTypeIds), shape)

                val inputs = HashMap<String, OnnxTensor>(3)
                val expected = session.inputNames
                if ("input_ids" in expected) inputs["input_ids"] = tIds
                if ("attention_mask" in expected) inputs["attention_mask"] = tMask
                if ("token_type_ids" in expected) inputs["token_type_ids"] = tTypes

                result = session.run(inputs)
                val rawOut = result[0].value
                val clsVec: FloatArray = when (rawOut) {
                    is Array<*> -> {
                        val batch0 = rawOut.firstOrNull()
                        when (batch0) {
                            is Array<*> -> (batch0.firstOrNull() as? FloatArray)?.copyOf() ?: return@synchronized null
                            is FloatArray -> batch0.copyOf()
                            else -> return@synchronized null
                        }
                    }
                    else -> return@synchronized null
                }
                l2Normalize(clsVec)
                resetIdleTimer()
                clsVec
            } catch (t: Throwable) {
                Log.e(TAG, "BGE encode failed: ${t.message}")
                null
            } finally {
                runCatching { result?.close() }
                runCatching { tIds?.close() }
                runCatching { tMask?.close() }
                runCatching { tTypes?.close() }
            }
        }
    }

    suspend fun downloadModel(
        context: Context,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        cancelDownloadFlag.set(false)
        // 1. Download vocab.txt first (tiny ~110 KB)
        val vocabFile = getVocabFile(context)
        if (!vocabFile.exists() || vocabFile.length() < 10_000L) {
            val vocabOk = downloadWithFallback(
                listOf(PRIMARY_VOCAB_URL, BACKUP_VOCAB_URL),
                vocabFile
            ) { _, _ -> }
            if (vocabOk.isFailure) return@withContext vocabOk
        }

        // 2. Download INT8 quantized ONNX model (~102 MB)
        val modelFile = getModelFile(context)
        val res = downloadWithFallback(
            listOf(PRIMARY_MODEL_URL, BACKUP_MODEL_URL),
            modelFile,
            onProgress
        )
        if (res.isSuccess && modelFile.length() < MIN_VALID_ONNX_BYTES) {
            modelFile.delete()
            return@withContext Result.failure(IllegalStateException("模型文件不完整"))
        }
        res
    }

    private fun downloadWithFallback(
        urls: List<String>,
        targetFile: File,
        onProgress: (Long, Long) -> Unit
    ): Result<File> {
        var lastErr: Throwable? = null
        for (urlStr in urls) {
            if (cancelDownloadFlag.get()) return Result.failure(IllegalStateException("下载已取消"))
            val attempt = runCatching { downloadSingle(urlStr, targetFile, onProgress) }
            if (attempt.isSuccess) return attempt
            lastErr = attempt.exceptionOrNull()
            Log.w(TAG, "BGE download failed from $urlStr: ${lastErr?.message}")
        }
        return Result.failure(lastErr ?: IllegalStateException("下载失败"))
    }

    private fun downloadSingle(
        initialUrl: String,
        targetFile: File,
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
                val loc = c.getHeaderField("Location") ?: throw IllegalStateException("重定向缺少 Location")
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
        val tmpFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        if (tmpFile.exists()) tmpFile.delete()
        try {
            val total = activeConn.contentLengthLong.takeIf { it > 0 } ?: (102L * 1024L * 1024L)
            var dl = 0L
            var lastNotify = 0L
            activeConn.inputStream.use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelDownloadFlag.get()) throw IllegalStateException("下载已取消")
                        val r = input.read(buf)
                        if (r == -1) break
                        output.write(buf, 0, r)
                        dl += r
                        val now = System.currentTimeMillis()
                        if (now - lastNotify >= 180L) {
                            lastNotify = now
                            onProgress(dl, total)
                        }
                    }
                }
            }
            onProgress(dl, total)
            if (targetFile.exists()) targetFile.delete()
            if (!tmpFile.renameTo(targetFile)) throw IllegalStateException("保存模型文件失败")
            return targetFile
        } catch (t: Throwable) {
            tmpFile.delete()
            throw t
        } finally {
            activeConn.disconnect()
        }
    }

    private fun resetIdleTimer() {
        idleFuture?.cancel(false)
        idleFuture = idleScheduler.schedule(
            {
                if (isLoadedInMemory()) {
                    Log.i(TAG, "Auto-unloading BGE ONNX after ${IDLE_UNLOAD_SECONDS}s idle")
                    unloadModel()
                }
            },
            IDLE_UNLOAD_SECONDS,
            TimeUnit.SECONDS
        )
    }

    fun l2Normalize(vec: FloatArray) {
        var sumSq = 0.0
        for (v in vec) sumSq += v * v
        val norm = sqrt(sumSq).toFloat()
        if (norm > 1e-8f) {
            for (i in vec.indices) vec[i] /= norm
        }
    }
}
