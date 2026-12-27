package com.lspledger.app.sync

import android.util.Xml
import com.lspledger.app.data.CategoryEntity
import com.lspledger.app.data.CustomRuleEntity
import com.lspledger.app.data.LedgerEventBus
import com.lspledger.app.data.LedgerRepository
import com.lspledger.app.data.RecordType
import com.lspledger.app.data.TransactionItem
import com.lspledger.app.data.formatCents
import com.lspledger.app.engine.LocalKotlinRuleEngine
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.math.abs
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
        val isZipXlsx = rawBytes.size >= 4 &&
            rawBytes[0] == 0x50.toByte() &&
            rawBytes[1] == 0x4B.toByte()
        val isOle2Xls = rawBytes.size >= 8 &&
            rawBytes[0] == 0xD0.toByte() &&
            rawBytes[1] == 0xCF.toByte() &&
            rawBytes[2] == 0x11.toByte() &&
            rawBytes[3] == 0xE0.toByte()
        val isExcel = isZipXlsx || isOle2Xls

        val rows: List<List<String>> = when {
            isZipXlsx -> parseXlsxFirstSheetRows(rawBytes)
            isOle2Xls -> parseLegacyXlsFirstSheetRows(rawBytes)
            else -> {
                val text = decodeBestEffort(rawBytes)
                text.lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .map { splitCsvLine(it) }
                    .toList()
            }
        }

        if (rows.isEmpty()) return ImportSummary(0, 0, "空文件")

        val headerIndex = rows.indexOfFirst { cols ->
            val joined = cols.joinToString(",")
            (joined.contains("日期") && joined.contains("收支类型") && joined.contains("金额")) ||
                (joined.contains("交易时间") && joined.contains("收/支")) ||
                (joined.contains("时间") && joined.contains("金额") && (joined.contains("分类") || joined.contains("类别")))
        }
        if (headerIndex < 0) {
            return ImportSummary(0, rows.size, if (isExcel) "未识别的 Excel 表头" else "未识别的 CSV 表头")
        }

        val headerCols = rows[headerIndex].map { it.trim().removePrefix("\uFEFF") }
        val isYimu = headerCols.any { it == "收支类型" } && headerCols.any { it == "类别" }
        val isWeChat = headerCols.any { it.contains("交易对方") } && headerCols.any { it.contains("金额(元)") }
        val isAlipay = headerCols.any { it.contains("交易分类") } && headerCols.any { it.contains("商品说明") }
        val formatName = when {
            isYimu -> if (isExcel) "一木记账 Excel" else "一木记账 CSV"
            isWeChat -> "微信官方账单"
            isAlipay -> "支付宝官方账单"
            else -> if (isExcel) "通用 Excel 账单" else "通用/钱迹 CSV"
        }

        val idxTime = headerCols.indexOfFirst { it.contains("时间") || it == "日期" }
        val idxType = headerCols.indexOfFirst { it == "收支类型" || it.contains("收/支") || it == "类型" }
        val idxCategory = headerCols.indexOfFirst { it == "类别" || it.contains("分类") || it == "交易类型" }
        val idxSubCategory = headerCols.indexOfFirst { it == "二级分类" }
        val idxAmount = headerCols.indexOfFirst { it == "金额" || it.contains("金额") }
        val idxAccount = headerCols.indexOfFirst { it == "账户" }
        val idxMerchant = headerCols.indexOfFirst { it.contains("交易对方") || it.contains("商户") }
        val idxNote = headerCols.indexOfFirst { it.contains("商品") || it.contains("备注") }
        val idxTags = headerCols.indexOfFirst { it.contains("标签") }

        val engine = LocalKotlinRuleEngine()
        val customRules = repo.queryCustomRulesSync()
        val existingTx = repo.transactions.value
        val existingSignatures = existingTx
            .map { "${it.occurredAt / 60000}_${it.amountCents}_${it.type.dbValue}_${it.note}" }
            .toMutableSet()

        var imported = 0
        var skipped = 0

        for (i in (headerIndex + 1) until rows.size) {
            val cols = rows[i]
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
            val parsedYuan = rawAmount.toDoubleOrNull()
            if (parsedYuan == null || abs(parsedYuan) <= 0.0) {
                skipped++
                continue
            }
            val amountCents = (abs(parsedYuan) * 100.0).roundToLong()

            val rawTime = cols.getOrNull(idxTime)?.trim().orEmpty()
            val occurredAt = parseTimeMillis(rawTime) ?: parseExcelSerialDateMillis(rawTime) ?: System.currentTimeMillis()

            val merchant = cols.getOrNull(idxMerchant)?.trim().orEmpty()
            val notePart = cols.getOrNull(idxNote)?.trim().orEmpty()
            val combinedNote = listOf(merchant, notePart)
                .filter { it.isNotEmpty() && it != "/" }
                .distinct()
                .joinToString(" · ")
                .take(80)

            val sig = "${occurredAt / 60000}_${amountCents}_${recordType.dbValue}_$combinedNote"
            if (!existingSignatures.add(sig)) {
                skipped++
                continue
            }

            val rawCat = cols.getOrNull(idxCategory)?.trim().orEmpty()
            val rawSubCat = if (idxSubCategory >= 0) cols.getOrNull(idxSubCategory)?.trim().orEmpty() else ""
            val accountTag = if (idxAccount >= 0) cols.getOrNull(idxAccount)?.trim().orEmpty() else ""
            val tags = cols.getOrNull(idxTags)
                ?.split("|", ",", "，")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?: emptyList()

            val resolvedCategoryName = if (isYimu) {
                mapYimuCategory(rawCat, rawSubCat, recordType)
            } else {
                val ruleGuess = engine.evaluateRawBill("IMPORT", "$rawCat $combinedNote", customRules)
                when {
                    !isWeChat && rawCat.isNotEmpty() && rawCat != "/" -> rawCat
                    ruleGuess.matched -> ruleGuess.category
                    else -> if (recordType == RecordType.EXPENSE) "其他支出" else "其他收入"
                }
            }

            val catId = if (resolvedCategoryName == "房租") {
                repo.findOrCreateCategoryIdSync("房租", RecordType.EXPENSE, "#FF9F43", "home")
            } else if (isYimu && resolvedCategoryName.isNotEmpty()) {
                repo.findOrCreateCategoryIdSync(
                    name = resolvedCategoryName,
                    type = recordType,
                    colorHex = if (recordType == RecordType.EXPENSE) "#4D96FF" else "#18A058",
                    iconKey = guessIconKeyForCategory(resolvedCategoryName)
                )
            } else {
                repo.findCategoryIdByNameSync(resolvedCategoryName, recordType)
            }

            val mergedTags = buildList {
                addAll(tags)
                if (accountTag.isNotEmpty()) add(accountTag)
                add(if (isYimu) "一木导入" else "导入")
            }.distinct()

            repo.addTransactionSync(
                type = recordType,
                amountCents = amountCents,
                categoryId = catId,
                tags = mergedTags,
                note = combinedNote,
                source = when {
                    isYimu -> "YIMU_IMPORT"
                    isWeChat -> "WECHAT_CSV"
                    isAlipay -> "ALIPAY_CSV"
                    else -> "CSV_IMPORT"
                },
                occurredAt = occurredAt,
                notify = false
            )
            imported++
        }

        if (imported > 0) {
            LedgerEventBus.notifyChanged()
        }

        return ImportSummary(imported, skipped, formatName)
    }

    private fun mapYimuCategory(cat: String, subCat: String, type: RecordType): String {
        val c = cat.trim()
        val s = subCat.trim()
        if (type == RecordType.INCOME) {
            return when {
                c.contains("工资") || s.contains("工资") -> "工资"
                c.contains("红包") || s.contains("红包") -> "红包"
                c.contains("转账") || s.contains("转账") -> "转账"
                c.contains("退款") || s.contains("退款") -> "退款"
                c.contains("理财") || s.contains("理财") -> "理财收益"
                c == "收入" || c.isEmpty() -> "其他收入"
                else -> c
            }
        }
        return when {
            c in setOf("食品餐饮", "餐饮", "午餐", "早餐", "晚餐", "夜宵", "外卖", "零食", "饮料", "水果") -> "餐饮"
            c in setOf("出行交通", "公交地铁", "打车", "交通", "交通出行", "加油", "停车") -> "交通"
            c in setOf("购物消费", "购物", "日用百货", "服饰", "数码") -> "购物"
            c in setOf("休闲娱乐", "娱乐", "影音娱乐", "游戏", "运动健身") -> "娱乐"
            c in setOf("房租", "住房", "租房") -> "房租"
            c in setOf("生活缴费", "水电煤", "话费", "通讯", "物业") -> "生活缴费"
            c in setOf("医疗", "就医", "药品", "医疗健康") -> "医疗"
            c.contains("红包") -> "红包"
            c.contains("转账") -> "转账"
            c.isEmpty() -> "其他支出"
            else -> c
        }
    }

    private fun guessIconKeyForCategory(name: String): String = when {
        name.contains("房") -> "home"
        name.contains("餐") || name.contains("食") -> "restaurant"
        name.contains("交") || name.contains("车") -> "directions_car"
        name.contains("购") -> "shopping_bag"
        name.contains("娱") -> "sports_esports"
        name.contains("医") -> "local_hospital"
        name.contains("红") -> "redeem"
        name.contains("转") -> "swap_horiz"
        else -> "category"
    }

    /**
     * Pure-Java legacy .xls (OLE2 BIFF8, Excel 97-2003) first-sheet reader via JExcelAPI.
     * Used by Yimu Accounting and several Chinese banking/accounting exports.
     */
    private fun parseLegacyXlsFirstSheetRows(xlsBytes: ByteArray): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val settings = jxl.WorkbookSettings().apply {
            setSuppressWarnings(true)
        }
        val workbook = jxl.Workbook.getWorkbook(ByteArrayInputStream(xlsBytes), settings)
        try {
            if (workbook.numberOfSheets <= 0) return emptyList()
            val sheet = workbook.getSheet(0)
            val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            for (r in 0 until sheet.rows) {
                val cols = ArrayList<String>(sheet.columns)
                var hasText = false
                for (c in 0 until sheet.columns) {
                    val cell = sheet.getCell(c, r)
                    val value = when (cell) {
                        is jxl.DateCell -> dateFmt.format(cell.date)
                        is jxl.NumberCell -> cell.value.toString()
                        else -> cell.contents ?: ""
                    }.trim()
                    if (value.isNotEmpty()) hasText = true
                    cols.add(value)
                }
                if (hasText) rows.add(cols)
            }
        } finally {
            workbook.close()
        }
        return rows
    }

    /**
     * Zero-dependency pure-Kotlin XLSX (OpenXML) first-sheet reader using Android's ZipInputStream + XmlPullParser.
     */
    private fun parseXlsxFirstSheetRows(xlsxBytes: ByteArray): List<List<String>> {
        var sharedStringsBytes: ByteArray? = null
        var sheetBytes: ByteArray? = null

        ZipInputStream(ByteArrayInputStream(xlsxBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name.lowercase(Locale.ROOT)
                when {
                    name == "xl/sharedstrings.xml" -> sharedStringsBytes = zis.readBytes()
                    name == "xl/worksheets/sheet1.xml" -> sheetBytes = zis.readBytes()
                    sheetBytes == null && name.startsWith("xl/worksheets/sheet") && name.endsWith(".xml") -> {
                        sheetBytes = zis.readBytes()
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val sheetData = sheetBytes ?: return emptyList()
        val sharedStrings = sharedStringsBytes?.let { parseSharedStringsXml(it) } ?: emptyList()
        return parseWorksheetXml(sheetData, sharedStrings)
    }

    private fun parseSharedStringsXml(bytes: ByteArray): List<String> {
        val result = mutableListOf<String>()
        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(bytes), "UTF-8")
        var inSi = false
        var inT = false
        val current = StringBuilder()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name
                    if (tag == "si") {
                        inSi = true
                        current.setLength(0)
                    } else if (inSi && tag == "t") {
                        inT = true
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inSi && inT) current.append(parser.text ?: "")
                }
                XmlPullParser.END_TAG -> {
                    val tag = parser.name
                    if (tag == "t") {
                        inT = false
                    } else if (tag == "si") {
                        inSi = false
                        result.add(current.toString())
                    }
                }
            }
            event = parser.next()
        }
        return result
    }

    private fun parseWorksheetXml(bytes: ByteArray, sharedStrings: List<String>): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(bytes), "UTF-8")

        var currentRow: MutableList<String>? = null
        var cellType: String? = null
        var cellColIdx = -1
        var inValue = false
        var inInlineT = false
        val valueBuf = StringBuilder()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "row" -> currentRow = mutableListOf()
                        "c" -> {
                            cellType = parser.getAttributeValue(null, "t")
                            val ref = parser.getAttributeValue(null, "r")
                            cellColIdx = if (!ref.isNullOrEmpty()) excelRefToColIndex(ref) else (currentRow?.size ?: 0)
                            valueBuf.setLength(0)
                        }
                        "v" -> inValue = true
                        "t" -> if (cellType == "inlineStr") inInlineT = true
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inValue || inInlineT) {
                        valueBuf.append(parser.text ?: "")
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "v" -> inValue = false
                        "t" -> inInlineT = false
                        "c" -> {
                            val row = currentRow
                            if (row != null && cellColIdx >= 0) {
                                while (row.size <= cellColIdx) row.add("")
                                val rawVal = valueBuf.toString()
                                val resolved = if (cellType == "s") {
                                    rawVal.trim().toIntOrNull()?.let { sharedStrings.getOrNull(it) } ?: ""
                                } else {
                                    rawVal
                                }
                                row[cellColIdx] = resolved
                            }
                            cellType = null
                            cellColIdx = -1
                        }
                        "row" -> {
                            val row = currentRow
                            if (row != null && row.any { it.isNotBlank() }) {
                                rows.add(row)
                            }
                            currentRow = null
                        }
                    }
                }
            }
            event = parser.next()
        }
        return rows
    }

    private fun excelRefToColIndex(ref: String): Int {
        var col = 0
        for (ch in ref) {
            if (ch in 'A'..'Z') {
                col = col * 26 + (ch - 'A' + 1)
            } else if (ch in 'a'..'z') {
                col = col * 26 + (ch - 'a' + 1)
            } else {
                break
            }
        }
        return (col - 1).coerceAtLeast(0)
    }

    private fun parseExcelSerialDateMillis(raw: String): Long? {
        val serial = raw.toDoubleOrNull() ?: return null
        if (serial < 25569.0 || serial > 80000.0) return null
        val epochDays = serial - 25569.0
        // Adjust for local timezone offset since Excel serial dates are local wall-clock time
        val utcMs = (epochDays * 86_400_000.0).roundToLong()
        val tzOffset = java.util.TimeZone.getDefault().getOffset(utcMs)
        return utcMs - tzOffset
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
