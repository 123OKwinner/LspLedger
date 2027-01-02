package com.lspledger.app.engine

import android.content.ContentValues
import android.content.Context
import android.util.Log
import com.lspledger.app.data.CategoryEntity
import com.lspledger.app.data.LedgerDatabaseHelper
import com.lspledger.app.data.LedgerRepository
import com.lspledger.app.data.RecordType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

/**
 * On-device self-training classification head on top of frozen `bge-base-zh-v1.5` (768-dim).
 * - Zero-shot Chinese semantic prototypes for cold start (works on unseen merchants & new custom categories)
 * - Online incremental prototype + discriminative margin updates persisted in SQLite (`bge_prototypes`)
 * - Automatically learns whenever the user confirms a popup, corrects a category, or runs batch training on history
 */
object BgeOnlineClassifier {
    private const val TAG = "LspLedgerBGE"
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // In-memory cache of zero-shot BGE embeddings for category descriptions
    private val zeroShotCache = ConcurrentHashMap<String, FloatArray>()

    private val categoryDescriptions: Map<String, String> = mapOf(
        "餐饮" to "食品餐饮 餐厅 外卖 瑞幸咖啡 星巴克 麦当劳 肯德基 奶茶 咖啡 早餐 午餐 晚餐 便利店 零食 美团外卖 饿了么 火锅 面馆",
        "交通" to "出行交通 打车 滴滴出行 高德打车 快车 车费 公交 地铁 火车 机票 加油 停车 顺丰 快递",
        "购物" to "购物消费 淘宝 京东 天猫 拼多多 自营旗舰店 购买 超市 百货 服饰 数码 蓝牙耳机 日用品",
        "娱乐" to "休闲娱乐 猫眼电影 淘票票 电影票 购票 游戏 影音 会员 抖音 哔哩哔哩 健身 KTV",
        "居住" to "房租 租金 房东 租房 押金 物业 水电 燃气 宽带",
        "居住" to "居住 物业费 水费 供水 电费 国家电网 供电 燃气 宽带 生活缴费 家具 家电",
        "生活缴费" to "生活缴费 水费 电费 国家电网 燃气费 物业费 宽带 话费 供暖",
        "医疗" to "医疗 健康 医院 诊所 老百姓大药房 药房 药店 买药 体检 挂号 口腔",
        "学习" to "学习 教育 书籍 课程 培训 考试 文具 会员",
        "红包" to "微信红包 收到红包 红包 恭喜发财 大吉大利 群红包",
        "转账" to "微信转账 支付宝转账 个人转账 好友转账 转账收款",
        "工资" to "工资 薪资 薪酬 代发工资 发薪 绩效",
        "奖金" to "奖金 年终奖 绩效奖 补贴 津贴",
        "退款" to "退款 退货 售后 淘宝退款 原路退回 撤销",
        "理财" to "理财 基金 股票 收益 分红 利息",
        "理财收益" to "理财收益 基金 分红 利息",
        "其他" to "其他 其他支出 微信转账转出 个人转账 日常杂项",
        "其他收入" to "其他收入 微信转账已收款 淘宝商品退款 零星收入"
    )

    private val boilerplateRegex = Regex(
        "\\[WCDB[^\\]]*\\]|微信支付凭证|微信支付|支付宝付款成功|支付宝退款到账|支付宝|付款金额|支付方式|付款方式|收款方[:：]?|商户[:：]?|对方[:：]?|零钱|花呗|余额宝|付款成功|支付成功|扣款|已付款|已退回|已存入|¥[0-9.,]+|￥[0-9.,]+|[0-9.,]+元"
    )

    internal fun extractSemanticCore(rawText: String): String {
        val cleaned = LocalSlmEngine.preprocessRawForSlm(rawText)
        val stripped = boilerplateRegex.replace(cleaned, " ")
            .replace("|", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (stripped.length >= 2) stripped else cleaned
    }

    /**
     * Persist zero-shot category embeddings on disk so cold start runs ONLY 1 ONNX pass
     * instead of 15+ passes.
     */
    private fun getOrComputeZeroShotVec(context: Context, categoryName: String): FloatArray? {
        zeroShotCache[categoryName]?.let { return it }
        val desc = categoryDescriptions[categoryName] ?: categoryName
        val cacheDir = java.io.File(BgeOnnxEncoder.getBgeDir(context), "zs_cache").apply { if (!exists()) mkdirs() }
        val keyHash = "${categoryName}_${desc.hashCode()}".hashCode().toUInt().toString(16)
        val cacheFile = java.io.File(cacheDir, "$keyHash.vec")
        if (cacheFile.exists() && cacheFile.length() == (BgeOnnxEncoder.EMBEDDING_DIM * 4).toLong()) {
            val loaded = bytesToFloats(cacheFile.readBytes())
            if (loaded.size == BgeOnnxEncoder.EMBEDDING_DIM) {
                zeroShotCache[categoryName] = loaded
                return loaded
            }
        }
        val vec = BgeOnnxEncoder.encodeSync(context, desc) ?: return null
        zeroShotCache[categoryName] = vec
        runCatching { cacheFile.writeBytes(floatsToBytes(vec)) }
        return vec
    }

    private val incomeCues = listOf("已收款", "收到转账", "收款", "到账", "退款", "退回", "工资", "奖金", "收益", "收到红包", "领取了", "入账")
    private val expenseCues = listOf("付款", "支付", "消费", "扣款", "扣费", "实付", "发出", "转出", "闪购", "点餐", "打车", "充值", "缴费", "刷卡")

    private data class LearnedPrototype(
        val sampleCount: Int,
        val sumVector: FloatArray
    )

    /**
     * Classify a bill using bge-base-zh-v1.5 + SQLite self-trained prototypes.
     * Falls back transparently to LocalSemanticClassifier if BGE ONNX hasn't been downloaded yet.
     */
    fun classifySync(
        context: Context,
        source: String,
        rawText: String,
        categories: List<CategoryEntity>
    ): LocalSlmResult {
        if (!BgeOnnxEncoder.isModelAvailable(context)) {
            return LocalSemanticClassifier.parseBillSync(context, source, rawText, categories)
        }

        val startMs = System.currentTimeMillis()
        val cleanText = LocalSlmEngine.preprocessRawForSlm(rawText)
        val ruleEngine = LocalKotlinRuleEngine()
        val ruleEval = ruleEngine.evaluateRawBill(source, rawText, emptyList())
        val amountCents = ruleEval.amountCents

        val isOutgoing = rawText.contains("isSend=1") ||
            cleanText.contains("微信转账转出") ||
            cleanText.contains("待对方收款") ||
            cleanText.contains("发出转账") ||
            cleanText.contains("已支付") ||
            cleanText.contains("付款给")

        // Only ignore INCOMING unaccepted transfer prompts ("待你收款" / "收到微信转账待收款").
        // Outgoing transfers (isSend=1 / 待对方收款) already deducted money and MUST be recorded!
        val isIncomingPending = !isOutgoing && (
            cleanText.contains("待你收款") ||
                cleanText.contains("收到微信转账待收款") ||
                cleanText.contains("[转账] 请收款") ||
                (cleanText.contains("请收款") && !cleanText.contains("已收款"))
            )
        if (isIncomingPending) {
            return LocalSlmResult(
                ok = true,
                isBill = false,
                recordType = RecordType.EXPENSE,
                amountCents = amountCents,
                category = "其他",
                note = cleanText.take(16),
                latencyMs = System.currentTimeMillis() - startMs,
                rawOutput = "BGE: incoming pending transfer ignored"
            )
        }

        val definiteDir = LocalSlmEngine.detectDefiniteDirection(rawText)
        val incHits = incomeCues.count { cleanText.contains(it) }
        val expHits = expenseCues.count { cleanText.contains(it) }
        val predictedType = definiteDir ?: if (!isOutgoing && incHits > expHits) RecordType.INCOME else RecordType.EXPENSE

        val semanticQuery = extractSemanticCore(rawText)
        val queryVec = BgeOnnxEncoder.encodeSync(context, semanticQuery)
            ?: return LocalSemanticClassifier.parseBillSync(context, source, rawText, categories)

        val candidates = categories.filter { it.type == predictedType }
        if (candidates.isEmpty()) {
            val fb = if (predictedType == RecordType.EXPENSE) "其他" else "其他收入"
            return LocalSlmResult(
                ok = true,
                isBill = true,
                recordType = predictedType,
                amountCents = amountCents,
                category = fb,
                note = ruleEval.merchant.ifBlank { cleanText.take(16) },
                latencyMs = System.currentTimeMillis() - startMs,
                rawOutput = "BGE: no candidates"
            )
        }

        val learnedMap = loadPrototypesSync(context, predictedType)

        var bestCat = candidates.first().name
        var bestScore = Float.NEGATIVE_INFINITY
        var bestSource = "zero-shot"

        for (cat in candidates) {
            val zeroShotVec = getOrComputeZeroShotVec(context, cat.name)
            val zsSim = if (zeroShotVec != null) dot(queryVec, zeroShotVec) else 0f

            val learned = learnedMap[cat.name]
            val finalScore = if (learned != null && learned.sampleCount > 0) {
                val protoUnit = learned.sumVector.copyOf().also { BgeOnnxEncoder.l2Normalize(it) }
                val learnedSim = dot(queryVec, protoUnit)
                // Cap personal history weight at 0.35 so noisy historical boilerplate never hijacks clean semantics
                val alpha = (learned.sampleCount.toFloat() / (learned.sampleCount + 8f)).coerceIn(0.10f, 0.35f)
                alpha * learnedSim + (1f - alpha) * zsSim
            } else {
                zsSim
            }

            if (finalScore > bestScore) {
                bestScore = finalScore
                bestCat = cat.name
                bestSource = if (learned != null && learned.sampleCount > 0) {
                    "自学习(${learned.sampleCount}条)+语义"
                } else {
                    "零样本语义"
                }
            }
        }

        val latencyMs = System.currentTimeMillis() - startMs
        return LocalSlmResult(
            ok = true,
            isBill = true,
            recordType = predictedType,
            amountCents = amountCents,
            category = bestCat,
            note = ruleEval.merchant.ifBlank { cleanText.take(16) },
            latencyMs = latencyMs,
            rawOutput = "BGE-v1.5 [$bestSource] -> $bestCat (sim=${"%.3f".format(bestScore)})"
        )
    }

    /**
     * Online self-training: updates the local SQLite classification head immediately in background
     * whenever the user confirms a bill or corrects a category.
     */
    fun learnAsync(
        context: Context,
        rawText: String,
        targetCategory: String,
        recordType: RecordType,
        previousWrongCategory: String? = null
    ) {
        val appCtx = context.applicationContext
        if (!BgeOnnxEncoder.isModelAvailable(appCtx)) return
        if (rawText.isBlank() || targetCategory.isBlank()) return

        bgScope.launch {
            runCatching {
                learnSampleSync(appCtx, rawText, targetCategory, recordType, previousWrongCategory)
            }.onFailure {
                Log.w(TAG, "Online self-train failed: ${it.message}")
            }
        }
    }

    fun learnSampleSync(
        context: Context,
        rawText: String,
        targetCategory: String,
        recordType: RecordType,
        previousWrongCategory: String? = null
    ): Boolean {
        val cleanText = LocalSlmEngine.preprocessRawForSlm(rawText)
        if (cleanText.length < 2) return false
        val vec = BgeOnnxEncoder.encodeSync(context, cleanText) ?: return false

        val helper = LedgerDatabaseHelper(context)
        val db = helper.writableDatabase

        // 1. Positive update on target category
        val existing = loadSinglePrototype(db, targetCategory, recordType)
        val updatedVec = existing?.sumVector?.copyOf() ?: FloatArray(vec.size)
        val weight = if (previousWrongCategory != null && previousWrongCategory != targetCategory) 1.5f else 1.0f
        for (i in vec.indices) {
            updatedVec[i] += weight * vec[i]
        }
        val newCount = (existing?.sampleCount ?: 0) + 1
        savePrototype(db, targetCategory, recordType, newCount, updatedVec)

        // 2. Gentle discriminative negative margin update on previously wrong category
        if (previousWrongCategory != null && previousWrongCategory != targetCategory) {
            val wrong = loadSinglePrototype(db, previousWrongCategory, recordType)
            if (wrong != null && wrong.sampleCount > 0) {
                val adj = wrong.sumVector.copyOf()
                for (i in vec.indices) {
                    adj[i] -= 0.35f * vec[i]
                }
                savePrototype(db, previousWrongCategory, recordType, wrong.sampleCount, adj)
            }
        }

        Log.i(TAG, "Self-trained BGE head: cat=$targetCategory type=${recordType.dbValue} count=$newCount")
        return true
    }

    /**
     * Batch self-training on all existing user transactions in SQLite (e.g. imported Yimu bills).
     * Returns number of samples learned.
     */
    fun trainFromHistorySync(
        context: Context,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): Int {
        if (!BgeOnnxEncoder.isModelAvailable(context)) return 0
        val repo = LedgerRepository(context)
        val txs = repo.queryTransactionsSync().filter { it.note.isNotBlank() }
        if (txs.isEmpty()) return 0

        val helper = LedgerDatabaseHelper(context)
        val db = helper.writableDatabase
        // Rebuild clean prototypes from full history so repeated training doesn't double-count
        db.delete("bge_prototypes", null, null)

        val accum = HashMap<Pair<String, RecordType>, Pair<Int, FloatArray>>()
        var learned = 0
        val total = txs.size

        txs.forEachIndexed { idx, tx ->
            val vec = BgeOnnxEncoder.encodeSync(context, tx.note)
            if (vec != null) {
                val key = tx.categoryName to tx.type
                val cur = accum[key]
                if (cur == null) {
                    accum[key] = 1 to vec.copyOf()
                } else {
                    val sum = cur.second
                    for (i in vec.indices) sum[i] += vec[i]
                    accum[key] = (cur.first + 1) to sum
                }
                learned++
            }
            if ((idx + 1) % 5 == 0 || idx == total - 1) {
                onProgress(idx + 1, total)
            }
        }

        db.beginTransaction()
        try {
            accum.forEach { (key, pair) ->
                savePrototype(db, key.first, key.second, pair.first, pair.second)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        Log.i(TAG, "Batch self-trained BGE head from $learned/$total historical bills (${accum.size} categories)")
        return learned
    }

    fun getTrainedStatsSync(context: Context): Pair<Int, Int> {
        val helper = LedgerDatabaseHelper(context)
        val db = helper.readableDatabase
        return db.rawQuery("SELECT COUNT(*), COALESCE(SUM(sample_count), 0) FROM bge_prototypes", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) to c.getInt(1) else 0 to 0
        }
    }

    fun clearZeroShotMemoryCache() {
        zeroShotCache.clear()
    }

    private fun loadPrototypesSync(context: Context, type: RecordType): Map<String, LearnedPrototype> {
        val helper = LedgerDatabaseHelper(context)
        val db = helper.readableDatabase
        val map = HashMap<String, LearnedPrototype>()
        db.rawQuery(
            "SELECT category_name, sample_count, sum_vector FROM bge_prototypes WHERE record_type = ?",
            arrayOf(type.dbValue)
        ).use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0)
                val count = c.getInt(1)
                val blob = c.getBlob(2)
                val vec = bytesToFloats(blob)
                if (vec.size == BgeOnnxEncoder.EMBEDDING_DIM) {
                    map[name] = LearnedPrototype(count, vec)
                }
            }
        }
        return map
    }

    private fun loadSinglePrototype(
        db: android.database.sqlite.SQLiteDatabase,
        categoryName: String,
        type: RecordType
    ): LearnedPrototype? {
        db.rawQuery(
            "SELECT sample_count, sum_vector FROM bge_prototypes WHERE category_name = ? AND record_type = ? LIMIT 1",
            arrayOf(categoryName, type.dbValue)
        ).use { c ->
            if (c.moveToFirst()) {
                val count = c.getInt(0)
                val vec = bytesToFloats(c.getBlob(1))
                if (vec.size == BgeOnnxEncoder.EMBEDDING_DIM) {
                    return LearnedPrototype(count, vec)
                }
            }
        }
        return null
    }

    private fun savePrototype(
        db: android.database.sqlite.SQLiteDatabase,
        categoryName: String,
        type: RecordType,
        count: Int,
        sumVector: FloatArray
    ) {
        val values = ContentValues().apply {
            put("category_name", categoryName)
            put("record_type", type.dbValue)
            put("sample_count", count)
            put("sum_vector", floatsToBytes(sumVector))
            put("updated_at", System.currentTimeMillis())
        }
        db.insertWithOnConflict(
            "bge_prototypes",
            null,
            values,
            android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    private fun floatsToBytes(arr: FloatArray): ByteArray {
        val buf = ByteBuffer.allocate(arr.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in arr) buf.putFloat(v)
        return buf.array()
    }

    private fun bytesToFloats(bytes: ByteArray): FloatArray {
        val count = bytes.size / 4
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(count) { buf.getFloat() }
    }

    private fun dot(a: FloatArray, b: FloatArray): Float {
        val n = minOf(a.size, b.size)
        var s = 0f
        for (i in 0 until n) s += a[i] * b[i]
        return s
    }
}
