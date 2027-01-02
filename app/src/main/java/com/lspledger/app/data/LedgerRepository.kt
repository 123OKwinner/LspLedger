package com.lspledger.app.data

import android.content.ContentValues
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class LedgerRepository(context: Context) {

    private val appContext = context.applicationContext
    private val dbHelper = LedgerDatabaseHelper(appContext)

    private val _categories = MutableStateFlow<List<CategoryEntity>>(emptyList())
    val categories: StateFlow<List<CategoryEntity>> = _categories.asStateFlow()

    private val _transactions = MutableStateFlow<List<TransactionItem>>(emptyList())
    val transactions: StateFlow<List<TransactionItem>> = _transactions.asStateFlow()

    private val _rawEvents = MutableStateFlow<List<RawEventItem>>(emptyList())
    val rawEvents: StateFlow<List<RawEventItem>> = _rawEvents.asStateFlow()

    private val _customRules = MutableStateFlow<List<CustomRuleEntity>>(emptyList())
    val customRules: StateFlow<List<CustomRuleEntity>> = _customRules.asStateFlow()

    private val _correctionLogs = MutableStateFlow<List<CorrectionLogItem>>(emptyList())
    val correctionLogs: StateFlow<List<CorrectionLogItem>> = _correctionLogs.asStateFlow()

    private val _daily7Stats = MutableStateFlow<List<DailyStat>>(emptyList())
    val daily7Stats: StateFlow<List<DailyStat>> = _daily7Stats.asStateFlow()

    private val _daily30Stats = MutableStateFlow<List<DailyStat>>(emptyList())
    val daily30Stats: StateFlow<List<DailyStat>> = _daily30Stats.asStateFlow()

    suspend fun refreshAll() = withContext(Dispatchers.IO) {
        val cats = queryCategories()
        val txs = queryTransactions()
        _categories.value = cats
        _transactions.value = txs
        _daily7Stats.value = computeLastNDaysStats(txs, 7)
        _daily30Stats.value = computeLastNDaysStats(txs, 30)
        _rawEvents.value = queryRawEvents()
        _customRules.value = queryCustomRules()
        _correctionLogs.value = queryCorrectionLogs()
    }

    fun recordCorrectionSync(
        transactionId: Long?,
        rawText: String,
        oldCategory: String,
        newCategory: String
    ) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            if (transactionId != null) put("transaction_id", transactionId) else putNull("transaction_id")
            put("raw_text", rawText)
            put("old_category", oldCategory)
            put("new_category", newCategory)
            put("created_at", System.currentTimeMillis())
        }
        db.insert("correction_logs", null, values)
        LedgerEventBus.notifyChanged()
    }

    fun queryCustomRulesSync(): List<CustomRuleEntity> = queryCustomRules()

    suspend fun addCustomRule(rule: CustomRuleEntity): Long = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("name", rule.name.trim())
            put("pattern", rule.pattern.trim())
            put("is_regex", if (rule.isRegex) 1 else 0)
            put("record_type", rule.recordType.dbValue)
            put("target_category", rule.targetCategory.trim())
            put("target_tags", rule.targetTags.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(","))
            put("priority", rule.priority)
            put("enabled", if (rule.enabled) 1 else 0)
            put("created_by", rule.createdBy)
            put("created_at", System.currentTimeMillis())
        }
        val id = db.insert("custom_rules", null, values)
        _customRules.value = queryCustomRules()
        id
    }

    suspend fun toggleCustomRule(id: Long, enabled: Boolean) = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply { put("enabled", if (enabled) 1 else 0) }
        db.update("custom_rules", values, "id = ?", arrayOf(id.toString()))
        _customRules.value = queryCustomRules()
    }

    suspend fun deleteCustomRule(id: Long) = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        db.delete("custom_rules", "id = ?", arrayOf(id.toString()))
        _customRules.value = queryCustomRules()
    }

    fun addTransactionSync(
        type: RecordType,
        amountCents: Long,
        categoryId: Long,
        tags: List<String>,
        note: String,
        source: String = "MANUAL",
        occurredAt: Long = System.currentTimeMillis(),
        notify: Boolean = true
    ): Long {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("type", type.dbValue)
            put("amount_cents", amountCents)
            put("category_id", categoryId)
            put("tags", tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(","))
            put("note", note.trim())
            put("source", source)
            put("occurred_at", occurredAt)
            put("created_at", System.currentTimeMillis())
        }
        val id = db.insert("transactions", null, values)
        if (notify) {
            LedgerEventBus.notifyChanged()
            com.lspledger.app.sync.WebDavAutoSync.scheduleOnDataChanged(appContext)
        }
        return id
    }

    fun findOrCreateCategoryIdSync(
        name: String,
        type: RecordType,
        colorHex: String = "#FF9F43",
        iconKey: String = "category"
    ): Long {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return findCategoryIdByNameSync(cleanName, type)
        val db = dbHelper.writableDatabase
        db.rawQuery(
            "SELECT id FROM categories WHERE name = ? AND type = ? LIMIT 1",
            arrayOf(cleanName, type.dbValue)
        ).use { cursor ->
            if (cursor.moveToFirst()) return cursor.getLong(0)
        }
        val values = ContentValues().apply {
            put("name", cleanName)
            put("type", type.dbValue)
            put("color_hex", colorHex)
            put("icon_key", iconKey)
            put("sort_order", 50)
        }
        val inserted = db.insert("categories", null, values)
        return if (inserted > 0L) inserted else findCategoryIdByNameSync(cleanName, type)
    }

    fun findCategoryIdByNameSync(name: String, type: RecordType): Long {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT id FROM categories WHERE name = ? AND type = ? LIMIT 1",
            arrayOf(name, type.dbValue)
        ).use { cursor ->
            if (cursor.moveToFirst()) return cursor.getLong(0)
        }
        db.rawQuery(
            "SELECT id FROM categories WHERE type = ? ORDER BY sort_order ASC, id ASC LIMIT 1",
            arrayOf(type.dbValue)
        ).use { cursor ->
            if (cursor.moveToFirst()) return cursor.getLong(0)
        }
        return 1L
    }

    fun isDuplicateRecentEventSync(source: String, amountCents: Long?, rawText: String, windowMs: Long = 15_000L): Boolean {
        val db = dbHelper.readableDatabase
        val since = System.currentTimeMillis() - windowMs
        // Only dedup against actually popped/recorded bills — NEVER let ignored/pending events
        // (SLM_IGNORED / NO_AMOUNT) block a real accepted/completed transfer seconds later!
        val cursor = if (amountCents != null && amountCents > 0L) {
            val sourcePrefix = source.substringBefore('_')
            db.rawQuery(
                """
                SELECT id FROM raw_events
                WHERE (source = ? OR source LIKE ?)
                  AND amount_cents = ?
                  AND status IN ('PENDING_OVERLAY', 'PENDING_OVERLAY_SLM', 'AUTO_NO_OVERLAY_PERM', 'AUTO_RECORDED_AI')
                  AND created_at >= ?
                LIMIT 1
                """.trimIndent(),
                arrayOf(source, "${sourcePrefix}_%", amountCents.toString(), since.toString())
            )
        } else {
            db.rawQuery(
                "SELECT id FROM raw_events WHERE source = ? AND raw_text = ? AND created_at >= ? LIMIT 1",
                arrayOf(source, rawText, since.toString())
            )
        }
        cursor.use { return it.moveToFirst() }
    }

    /**
     * Cross-source deduplication for bank SMS: returns true if WeChat/Alipay/UnionPay already
     * recorded or popped a bill with the exact same amount within [windowMs] (default 60s).
     */
    fun hasRecentAnySourceBillSync(amountCents: Long, windowMs: Long = 60_000L): Boolean {
        if (amountCents <= 0L) return false
        val db = dbHelper.readableDatabase
        val since = System.currentTimeMillis() - windowMs
        val cursor = db.rawQuery(
            """
            SELECT id FROM raw_events
            WHERE source NOT LIKE 'SMS%'
              AND amount_cents = ?
              AND status IN ('PENDING_OVERLAY', 'PENDING_OVERLAY_SLM', 'AUTO_NO_OVERLAY_PERM', 'AUTO_RECORDED_AI')
              AND created_at >= ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(amountCents.toString(), since.toString())
        )
        cursor.use { return it.moveToFirst() }
    }

    fun recordRawEventSync(
        source: String,
        rawText: String,
        amountCents: Long?,
        matchedCategory: String,
        confidence: Float,
        status: String
    ): Long {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("source", source)
            put("raw_text", rawText)
            if (amountCents != null) put("amount_cents", amountCents) else putNull("amount_cents")
            put("matched_category", matchedCategory)
            put("confidence", confidence)
            put("status", status)
            put("created_at", System.currentTimeMillis())
        }
        val id = db.insert("raw_events", null, values)
        LedgerEventBus.notifyChanged()
        return id
    }

    fun queryCategoriesSync(): List<CategoryEntity> = queryCategories()

    /**
     * Look up the user's most recently confirmed category for an exact merchant/stall note
     * (e.g. cryptic personal QR stalls like "uan" or "张*" that no AI can recognize on first sight).
     */
    fun findPreferredCategoryForMerchantSync(merchantName: String, type: RecordType): String? {
        val clean = merchantName.trim()
        if (clean.length < 2 || clean in setOf("微信支付", "支付宝", "转账", "红包", "零钱支付", "微信转账")) {
            return null
        }
        val db = dbHelper.readableDatabase
        db.rawQuery(
            """
            SELECT c.name
            FROM transactions t
            JOIN categories c ON t.category_id = c.id
            WHERE t.type = ? AND LOWER(TRIM(t.note)) = LOWER(?)
            ORDER BY t.occurred_at DESC, t.id DESC
            LIMIT 1
            """.trimIndent(),
            arrayOf(type.dbValue, clean)
        ).use { cursor ->
            if (cursor.moveToFirst()) return cursor.getString(0)
        }
        return null
    }

    fun queryAllRawEventsSync(limit: Int = 500): List<RawEventItem> {
        val db = dbHelper.readableDatabase
        val list = mutableListOf<RawEventItem>()
        db.rawQuery(
            """
            SELECT id, source, raw_text, amount_cents, matched_category, confidence, status, created_at
            FROM raw_events
            ORDER BY created_at DESC, id DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(
                    RawEventItem(
                        id = cursor.getLong(0),
                        source = cursor.getString(1) ?: "",
                        rawText = cursor.getString(2) ?: "",
                        amountCents = if (cursor.isNull(3)) null else cursor.getLong(3),
                        matchedCategory = cursor.getString(4) ?: "",
                        confidence = cursor.getFloat(5),
                        status = cursor.getString(6) ?: "",
                        createdAt = cursor.getLong(7)
                    )
                )
            }
        }
        return list
    }

    suspend fun addTransaction(
        type: RecordType,
        amountCents: Long,
        categoryId: Long,
        tags: List<String>,
        note: String,
        source: String = "MANUAL",
        occurredAt: Long = System.currentTimeMillis()
    ) = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("type", type.dbValue)
            put("amount_cents", amountCents)
            put("category_id", categoryId)
            put("tags", tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(","))
            put("note", note.trim())
            put("source", source)
            put("occurred_at", occurredAt)
            put("created_at", System.currentTimeMillis())
        }
        db.insert("transactions", null, values)
        val txList = queryTransactions()
        _transactions.value = txList
        _daily7Stats.value = computeLastNDaysStats(txList, 7)
        _daily30Stats.value = computeLastNDaysStats(txList, 30)
    }

    suspend fun deleteTransaction(id: Long) = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        db.delete("transactions", "id = ?", arrayOf(id.toString()))
        val txList = queryTransactions()
        _transactions.value = txList
        _daily7Stats.value = computeLastNDaysStats(txList, 7)
        _daily30Stats.value = computeLastNDaysStats(txList, 30)
    }

    suspend fun updateTransaction(
        id: Long,
        type: RecordType,
        amountCents: Long,
        categoryId: Long,
        tags: List<String>,
        note: String,
        oldCategoryName: String? = null,
        newCategoryName: String? = null
    ) = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("type", type.dbValue)
            put("amount_cents", amountCents)
            put("category_id", categoryId)
            put("tags", tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(","))
            put("note", note.trim())
        }
        db.update("transactions", values, "id = ?", arrayOf(id.toString()))
        if (!oldCategoryName.isNullOrBlank() && !newCategoryName.isNullOrBlank() && oldCategoryName != newCategoryName) {
            recordCorrectionSync(
                transactionId = id,
                rawText = note.trim(),
                oldCategory = oldCategoryName,
                newCategory = newCategoryName
            )
        }
        val txList = queryTransactions()
        _transactions.value = txList
        _daily7Stats.value = computeLastNDaysStats(txList, 7)
        _daily30Stats.value = computeLastNDaysStats(txList, 30)
        _correctionLogs.value = queryCorrectionLogs()
    }

    suspend fun addCategory(
        name: String,
        type: RecordType,
        colorHex: String,
        iconKey: String = "category"
    ): Boolean = withContext(Dispatchers.IO) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return@withContext false
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("name", trimmed)
            put("type", type.dbValue)
            put("color_hex", colorHex)
            put("icon_key", iconKey)
            put("sort_order", _categories.value.size)
        }
        val rowId = db.insert("categories", null, values)
        _categories.value = queryCategories()
        rowId > 0
    }

    suspend fun updateCategory(
        id: Long,
        name: String,
        colorHex: String,
        iconKey: String
    ): Boolean = withContext(Dispatchers.IO) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return@withContext false
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("name", trimmed)
            put("color_hex", colorHex)
            put("icon_key", iconKey)
        }
        val rows = db.update("categories", values, "id = ?", arrayOf(id.toString()))
        _categories.value = queryCategories()
        _transactions.value = queryTransactions()
        rows > 0
    }

    suspend fun deleteCategory(categoryId: Long): Boolean = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        return@withContext try {
            val rows = db.delete("categories", "id = ?", arrayOf(categoryId.toString()))
            _categories.value = queryCategories()
            rows > 0
        } catch (_: Throwable) {
            // Foreign key constraint: category is still referenced by existing transactions
            false
        }
    }

    fun computeCategoryStats(items: List<TransactionItem>, type: RecordType): List<CategoryStat> {
        val filtered = items.filter { it.type == type }
        val total = filtered.sumOf { it.amountCents }
        if (total <= 0L) return emptyList()
        return filtered
            .groupBy { it.categoryId }
            .map { (catId, group) ->
                val sum = group.sumOf { it.amountCents }
                val first = group.first()
                CategoryStat(
                    categoryId = catId,
                    categoryName = first.categoryName,
                    colorHex = first.categoryColorHex,
                    iconKey = first.categoryIconKey,
                    totalCents = sum,
                    count = group.size,
                    ratio = sum.toFloat() / total.toFloat()
                )
            }
            .sortedByDescending { it.totalCents }
    }

    fun computeLastNDaysStats(items: List<TransactionItem>, days: Int): List<DailyStat> {
        val sdf = SimpleDateFormat("MM/dd", Locale.getDefault())
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val result = mutableListOf<DailyStat>()
        for (offset in (days - 1) downTo 0) {
            val dayStart = (cal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -offset) }
            val startMs = dayStart.timeInMillis
            val endMs = startMs + 24L * 60 * 60 * 1000
            val dayItems = items.filter { it.occurredAt in startMs until endMs }
            result.add(
                DailyStat(
                    dayLabel = sdf.format(Date(startMs)),
                    expenseCents = dayItems.filter { it.type == RecordType.EXPENSE }.sumOf { it.amountCents },
                    incomeCents = dayItems.filter { it.type == RecordType.INCOME }.sumOf { it.amountCents }
                )
            )
        }
        return result
    }

    fun computeLast7DaysStats(items: List<TransactionItem>): List<DailyStat> =
        computeLastNDaysStats(items, 7)

    fun computeLast30DaysStats(items: List<TransactionItem>): List<DailyStat> =
        computeLastNDaysStats(items, 30)

    private fun queryCategories(): List<CategoryEntity> {
        val db = dbHelper.readableDatabase
        val list = mutableListOf<CategoryEntity>()
        db.rawQuery(
            "SELECT id, name, type, color_hex, icon_key, sort_order FROM categories ORDER BY sort_order ASC, id ASC",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(
                    CategoryEntity(
                        id = cursor.getLong(0),
                        name = cursor.getString(1),
                        type = RecordType.fromDb(cursor.getString(2)),
                        colorHex = cursor.getString(3),
                        iconKey = cursor.getString(4) ?: "category",
                        sortOrder = cursor.getInt(5)
                    )
                )
            }
        }
        return list
    }

    fun queryTransactionsSync(): List<TransactionItem> = queryTransactions()

    private fun queryTransactions(): List<TransactionItem> {
        val db = dbHelper.readableDatabase
        val list = mutableListOf<TransactionItem>()
        db.rawQuery(
            """
            SELECT t.id, t.type, t.amount_cents, t.category_id, c.name, c.color_hex, c.icon_key, t.tags, t.note, t.source, t.occurred_at
            FROM transactions t
            INNER JOIN categories c ON t.category_id = c.id
            ORDER BY t.occurred_at DESC, t.id DESC
            """.trimIndent(),
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val rawTags = cursor.getString(7) ?: ""
                list.add(
                    TransactionItem(
                        id = cursor.getLong(0),
                        type = RecordType.fromDb(cursor.getString(1)),
                        amountCents = cursor.getLong(2),
                        categoryId = cursor.getLong(3),
                        categoryName = cursor.getString(4),
                        categoryColorHex = cursor.getString(5),
                        categoryIconKey = cursor.getString(6) ?: "category",
                        tags = rawTags.split(",").map { it.trim() }.filter { it.isNotEmpty() },
                        note = cursor.getString(8) ?: "",
                        source = cursor.getString(9) ?: "MANUAL",
                        occurredAt = cursor.getLong(10)
                    )
                )
            }
        }
        return list
    }

    private fun queryRawEvents(limit: Int = 30): List<RawEventItem> {
        val db = dbHelper.readableDatabase
        val list = mutableListOf<RawEventItem>()
        db.rawQuery(
            "SELECT id, source, raw_text, amount_cents, matched_category, confidence, status, created_at FROM raw_events ORDER BY created_at DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(
                    RawEventItem(
                        id = cursor.getLong(0),
                        source = cursor.getString(1),
                        rawText = cursor.getString(2),
                        amountCents = if (cursor.isNull(3)) null else cursor.getLong(3),
                        matchedCategory = cursor.getString(4) ?: "",
                        confidence = cursor.getFloat(5),
                        status = cursor.getString(6) ?: "",
                        createdAt = cursor.getLong(7)
                    )
                )
            }
        }
        return list
    }

    private fun queryCustomRules(): List<CustomRuleEntity> {
        val db = dbHelper.readableDatabase
        val list = mutableListOf<CustomRuleEntity>()
        db.rawQuery(
            """
            SELECT id, name, pattern, is_regex, record_type, target_category, target_tags, priority, enabled, created_by, created_at
            FROM custom_rules
            ORDER BY priority ASC, id DESC
            """.trimIndent(),
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val rawTags = cursor.getString(6) ?: ""
                list.add(
                    CustomRuleEntity(
                        id = cursor.getLong(0),
                        name = cursor.getString(1),
                        pattern = cursor.getString(2),
                        isRegex = cursor.getInt(3) == 1,
                        recordType = RecordType.fromDb(cursor.getString(4)),
                        targetCategory = cursor.getString(5),
                        targetTags = rawTags.split(",").map { it.trim() }.filter { it.isNotEmpty() },
                        priority = cursor.getInt(7),
                        enabled = cursor.getInt(8) == 1,
                        createdBy = cursor.getString(9) ?: "USER",
                        createdAt = cursor.getLong(10)
                    )
                )
            }
        }
        return list
    }

    private fun queryCorrectionLogs(limit: Int = 20): List<CorrectionLogItem> {
        val db = dbHelper.readableDatabase
        val list = mutableListOf<CorrectionLogItem>()
        db.rawQuery(
            "SELECT id, transaction_id, raw_text, old_category, new_category, created_at FROM correction_logs ORDER BY created_at DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(
                    CorrectionLogItem(
                        id = cursor.getLong(0),
                        transactionId = if (cursor.isNull(1)) null else cursor.getLong(1),
                        rawText = cursor.getString(2) ?: "",
                        oldCategory = cursor.getString(3) ?: "",
                        newCategory = cursor.getString(4) ?: "",
                        createdAt = cursor.getLong(5)
                    )
                )
            }
        }
        return list
    }
}
