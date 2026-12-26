package com.lspledger.app.sync

import com.lspledger.app.data.CategoryEntity
import com.lspledger.app.data.CustomRuleEntity
import com.lspledger.app.data.LedgerRepository
import com.lspledger.app.data.RecordType
import com.lspledger.app.data.TransactionItem
import com.lspledger.app.data.formatCents
import com.lspledger.app.engine.LocalKotlinRuleEngine
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

data class ImportSummary(
    val importedCount: Int,
    val skippedCount: Int,
    val detectedFormat: String
)

/**
 * Handles:
 * 1. CSV export (Excel UTF-8 BOM compatible)
 * 2. Smart CSV import (WeChat official, Alipay official GBK/UTF-8, Qianji / LspLedger)
 * 3. Full JSON snapshot serialization / merge-restore for encrypted backups & WebDAV
 */
object BillTransferManager {

    private val exportDateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
    private val parseFormats = listOf(
        "yyyy-MM-dd HH:mm:ss",
        "yyyy/MM/dd HH:mm:ss",
        "yyyy-MM-dd HH:mm",
        "yyyy/MM/dd HH:mm",
        "yyyy-MM-dd"
    )

    fun exportToCsv(transactions: List<TransactionItem>): ByteArray {
        val sb = StringBuilder()
        sb.append('\uFEFF') // UTF-8 BOM for Excel Chinese support
        sb.appendLine("时间,类型,分类,金额,标签,备注,来源")
        transactions.forEach { tx ->
            val timeStr = exportDateFormat.format(Date(tx.occurredAt))
            val tagsStr = tx.tags.joinToString("|")
            sb.appendLine(
                listOf(
                    csvEscape(timeStr),
                    csvEscape(tx.type.label),
                    csvEscape(tx.categoryName),
                    formatCents(tx.amountCents),
                    csvEscape(tagsStr),
                    csvEscape(tx.note),
                    csvEscape(tx.source)
                ).joinToString(",")
            )
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    fun importFromCsvBytes(rawBytes: ByteArray, repo: LedgerRepository): ImportSummary {
        val text = decodeBestEffort(rawBytes)
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) return ImportSummary(0, 0, "空文件")

        val headerIndex = lines.indexOfFirst { line ->
            (line.contains("交易时间") && line.contains("收/支")) ||
                (line.contains("时间") && line.contains("金额") && line.contains("分类"))
        }
        if (headerIndex < 0) {
            return ImportSummary(0, lines.size, "未识别的 CSV 表头")
        }

        val headerCols = splitCsvLine(lines[headerIndex]).map { it.trim().removePrefix("\uFEFF") }
        val isWeChat = headerCols.any { it.contains("交易对方") } && headerCols.any { it.contains("金额(元)") }
        val isAlipay = headerCols.any { it.contains("交易分类") } && headerCols.any { it.contains("商品说明") }
        val formatName = when {
            isWeChat -> "微信官方账单"
            isAlipay -> "支付宝官方账单"
            else -> "通用/钱迹 CSV"
        }

        val idxTime = headerCols.indexOfFirst { it.contains("时间") }
        val idxType = headerCols.indexOfFirst { it.contains("收/支") || it == "类型" }
        val idxCategory = headerCols.indexOfFirst { it.contains("分类") || it == "交易类型" }
        val idxAmount = headerCols.indexOfFirst { it.contains("金额") }
        val idxMerchant = headerCols.indexOfFirst { it.contains("交易对方") || it.contains("商户") }
        val idxNote = headerCols.indexOfFirst { it.contains("商品") || it.contains("备注") }
        val idxTags = headerCols.indexOfFirst { it.contains("标签") }

        val engine = LocalKotlinRuleEngine()
        val customRules = repo.queryCustomRulesSync()
        val existingTx = repo.transactions.value
        val existingSignatures = existingTx.map { "${it.occurredAt / 60000}_${it.amountCents}_${it.type.dbValue}" }.toMutableSet()

        var imported = 0
        var skipped = 0

        for (i in (headerIndex + 1) until lines.size) {
            val cols = splitCsvLine(lines[i])
            if (cols.size < 3) {
                skipped++
                continue
            }

            val rawType = cols.getOrNull(idxType)?.trim().orEmpty()
            val recordType = when {
                rawType.contains("支出") -> RecordType.EXPENSE
                rawType.contains("收入") -> RecordType.INCOME
                else -> {
                    skipped++
                    continue
                }
            }

            val rawAmount = cols.getOrNull(idxAmount)
                ?.replace("¥", "")
                ?.replace("￥", "")
                ?.replace(",", "")
                ?.trim()
                .orEmpty()
            val yuan = rawAmount.toDoubleOrNull()
            if (yuan == null || yuan <= 0.0) {
                skipped++
                continue
            }
            val amountCents = (yuan * 100.0).roundToLong()

            val occurredAt = parseTimeMillis(cols.getOrNull(idxTime)?.trim().orEmpty()) ?: System.currentTimeMillis()
            val sig = "${occurredAt / 60000}_${amountCents}_${recordType.dbValue}"
            if (!existingSignatures.add(sig)) {
                skipped++
                continue
            }

            val merchant = cols.getOrNull(idxMerchant)?.trim().orEmpty()
            val notePart = cols.getOrNull(idxNote)?.trim().orEmpty()
            val combinedNote = listOf(merchant, notePart).filter { it.isNotEmpty() && it != "/" }.distinct().joinToString(" · ")
            val rawCat = cols.getOrNull(idxCategory)?.trim().orEmpty()
            val tags = cols.getOrNull(idxTags)
                ?.split("|", ",", "，")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?: emptyList()

            val ruleGuess = engine.evaluateRawBill("IMPORT", "$rawCat $combinedNote", customRules)
            val resolvedCategoryName = when {
                !isWeChat && rawCat.isNotEmpty() && rawCat != "/" -> rawCat
                ruleGuess.matched -> ruleGuess.category
                else -> if (recordType == RecordType.EXPENSE) "其他支出" else "其他收入"
            }

            val catId = repo.findCategoryIdByNameSync(resolvedCategoryName, recordType)
            repo.addTransactionSync(
                type = recordType,
                amountCents = amountCents,
                categoryId = catId,
                tags = (tags + listOf("导入")).distinct(),
                note = combinedNote.take(80),
                source = when {
                    isWeChat -> "WECHAT_CSV"
                    isAlipay -> "ALIPAY_CSV"
                    else -> "CSV_IMPORT"
                },
                occurredAt = occurredAt
            )
            imported++
        }

        return ImportSummary(imported, skipped, formatName)
    }

    fun exportFullSnapshotJson(
        categories: List<CategoryEntity>,
        transactions: List<TransactionItem>,
        rules: List<CustomRuleEntity>
    ): String {
        val root = JSONObject()
        root.put("version", 1)
        root.put("exportedAt", System.currentTimeMillis())

        val catsArr = JSONArray()
        categories.forEach { c ->
            catsArr.put(
                JSONObject().apply {
                    put("name", c.name)
                    put("type", c.type.dbValue)
                    put("colorHex", c.colorHex)
                }
            )
        }
        root.put("categories", catsArr)

        val rulesArr = JSONArray()
        rules.forEach { r ->
            rulesArr.put(
                JSONObject().apply {
                    put("name", r.name)
                    put("pattern", r.pattern)
                    put("isRegex", r.isRegex)
                    put("recordType", r.recordType.dbValue)
                    put("targetCategory", r.targetCategory)
                    put("targetTags", r.targetTags.joinToString(","))
                    put("priority", r.priority)
                    put("enabled", r.enabled)
                    put("createdBy", r.createdBy)
                }
            )
        }
        root.put("rules", rulesArr)

        val txArr = JSONArray()
        transactions.forEach { t ->
            txArr.put(
                JSONObject().apply {
                    put("type", t.type.dbValue)
                    put("amountCents", t.amountCents)
                    put("categoryName", t.categoryName)
                    put("tags", t.tags.joinToString(","))
                    put("note", t.note)
                    put("source", t.source)
                    put("occurredAt", t.occurredAt)
                }
            )
        }
        root.put("transactions", txArr)

        return root.toString()
    }

    suspend fun restoreSnapshotJson(jsonText: String, repo: LedgerRepository): ImportSummary {
        val root = JSONObject(jsonText)
        var importedTx = 0
        var skippedTx = 0

        val existingCats = repo.queryCategoriesSync().map { "${it.name}_${it.type.dbValue}" }.toMutableSet()
        val catsArr = root.optJSONArray("categories")
        if (catsArr != null) {
            for (i in 0 until catsArr.length()) {
                val c = catsArr.optJSONObject(i) ?: continue
                val name = c.optString("name").trim()
                val type = RecordType.fromDb(c.optString("type", "EXPENSE"))
                val color = c.optString("colorHex", "#4D96FF")
                if (name.isNotEmpty() && existingCats.add("${name}_${type.dbValue}")) {
                    repo.addCategory(name, type, color)
                }
            }
        }

        val existingRuleKeys = repo.queryCustomRulesSync().map { "${it.pattern}_${it.targetCategory}" }.toMutableSet()
        val rulesArr = root.optJSONArray("rules")
        if (rulesArr != null) {
            for (i in 0 until rulesArr.length()) {
                val r = rulesArr.optJSONObject(i) ?: continue
                val pattern = r.optString("pattern").trim()
                val targetCat = r.optString("targetCategory").trim()
                if (pattern.isNotEmpty() && targetCat.isNotEmpty() && existingRuleKeys.add("${pattern}_${targetCat}")) {
                    repo.addCustomRule(
                        CustomRuleEntity(
                            name = r.optString("name", pattern),
                            pattern = pattern,
                            isRegex = r.optBoolean("isRegex", false),
                            recordType = RecordType.fromDb(r.optString("recordType", "EXPENSE")),
                            targetCategory = targetCat,
                            targetTags = r.optString("targetTags").split(",").map { it.trim() }.filter { it.isNotEmpty() },
                            priority = r.optInt("priority", 100),
                            enabled = r.optBoolean("enabled", true),
                            createdBy = r.optString("createdBy", "BACKUP")
                        )
                    )
                }
            }
        }

        val existingSigs = repo.transactions.value
            .map { "${it.occurredAt / 60000}_${it.amountCents}_${it.type.dbValue}_${it.note}" }
            .toMutableSet()
        val txArr = root.optJSONArray("transactions")
        if (txArr != null) {
            for (i in 0 until txArr.length()) {
                val t = txArr.optJSONObject(i) ?: continue
                val type = RecordType.fromDb(t.optString("type", "EXPENSE"))
                val amountCents = t.optLong("amountCents", 0L)
                val occurredAt = t.optLong("occurredAt", System.currentTimeMillis())
                val note = t.optString("note", "")
                if (amountCents <= 0L) {
                    skippedTx++
                    continue
                }
                val sig = "${occurredAt / 60000}_${amountCents}_${type.dbValue}_$note"
                if (!existingSigs.add(sig)) {
                    skippedTx++
                    continue
                }
                val catName = t.optString("categoryName", "")
                val catId = repo.findCategoryIdByNameSync(catName, type)
                val tags = t.optString("tags").split(",").map { it.trim() }.filter { it.isNotEmpty() }
                repo.addTransactionSync(
                    type = type,
                    amountCents = amountCents,
                    categoryId = catId,
                    tags = tags,
                    note = note,
                    source = t.optString("source", "BACKUP"),
                    occurredAt = occurredAt
                )
                importedTx++
            }
        }

        repo.refreshAll()
        return ImportSummary(importedTx, skippedTx, "加密备份快照")
    }

    private fun decodeBestEffort(bytes: ByteArray): String {
        val utf8 = String(bytes, Charsets.UTF_8)
        return if (!utf8.contains('\uFFFD')) {
            utf8
        } else {
            runCatching { String(bytes, Charset.forName("GBK")) }.getOrDefault(utf8)
        }
    }

    private fun parseTimeMillis(raw: String): Long? {
        if (raw.isEmpty()) return null
        for (pattern in parseFormats) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.getDefault()).parse(raw)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    private fun csvEscape(value: String): String {
        val escaped = value.replace("\"", "\"\"")
        return if (escaped.contains(',') || escaped.contains('"') || escaped.contains('\n')) {
            "\"$escaped\""
        } else {
            escaped
        }
    }

    private fun splitCsvLine(line: String): List<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' && inQuotes && i + 1 < line.length && line[i + 1] == '"' -> {
                    current.append('"')
                    i++
                }
                ch == '"' -> inQuotes = !inQuotes
                ch == ',' && !inQuotes -> {
                    out.add(current.toString())
                    current.setLength(0)
                }
                else -> current.append(ch)
            }
            i++
        }
        out.add(current.toString())
        return out
    }
}
