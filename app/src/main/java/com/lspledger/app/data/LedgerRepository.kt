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

    private val dbHelper = LedgerDatabaseHelper(context)

    private val _categories = MutableStateFlow<List<CategoryEntity>>(emptyList())
    val categories: StateFlow<List<CategoryEntity>> = _categories.asStateFlow()

    private val _transactions = MutableStateFlow<List<TransactionItem>>(emptyList())
    val transactions: StateFlow<List<TransactionItem>> = _transactions.asStateFlow()

    private val _rawEvents = MutableStateFlow<List<RawEventItem>>(emptyList())
    val rawEvents: StateFlow<List<RawEventItem>> = _rawEvents.asStateFlow()

    suspend fun refreshAll() = withContext(Dispatchers.IO) {
        _categories.value = queryCategories()
        _transactions.value = queryTransactions()
        _rawEvents.value = queryRawEvents()
    }

    fun addTransactionSync(
        type: RecordType,
        amountCents: Long,
        categoryId: Long,
        tags: List<String>,
        note: String,
        source: String = "MANUAL",
        occurredAt: Long = System.currentTimeMillis()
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
        LedgerEventBus.notifyChanged()
        return id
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

    fun isDuplicateRecentEventSync(source: String, amountCents: Long?, rawText: String, windowMs: Long = 60_000L): Boolean {
        val db = dbHelper.readableDatabase
        val since = System.currentTimeMillis() - windowMs
        val cursor = if (amountCents != null) {
            db.rawQuery(
                "SELECT id FROM raw_events WHERE source = ? AND amount_cents = ? AND created_at >= ? LIMIT 1",
                arrayOf(source, amountCents.toString(), since.toString())
            )
        } else {
            db.rawQuery(
                "SELECT id FROM raw_events WHERE source = ? AND raw_text = ? AND created_at >= ? LIMIT 1",
                arrayOf(source, rawText, since.toString())
            )
        }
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
        _transactions.value = queryTransactions()
    }

    suspend fun deleteTransaction(id: Long) = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        db.delete("transactions", "id = ?", arrayOf(id.toString()))
        _transactions.value = queryTransactions()
    }

    suspend fun addCategory(
        name: String,
        type: RecordType,
        colorHex: String
    ): Boolean = withContext(Dispatchers.IO) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return@withContext false
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("name", trimmed)
            put("type", type.dbValue)
            put("color_hex", colorHex)
            put("sort_order", _categories.value.size)
        }
        val rowId = db.insert("categories", null, values)
        _categories.value = queryCategories()
        rowId > 0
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
                    totalCents = sum,
                    count = group.size,
                    ratio = sum.toFloat() / total.toFloat()
                )
            }
            .sortedByDescending { it.totalCents }
    }

    fun computeLast7DaysStats(items: List<TransactionItem>): List<DailyStat> {
        val sdf = SimpleDateFormat("MM/dd", Locale.getDefault())
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val result = mutableListOf<DailyStat>()
        for (offset in 6 downTo 0) {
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

    private fun queryCategories(): List<CategoryEntity> {
        val db = dbHelper.readableDatabase
        val list = mutableListOf<CategoryEntity>()
        db.rawQuery(
            "SELECT id, name, type, color_hex, sort_order FROM categories ORDER BY sort_order ASC, id ASC",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(
                    CategoryEntity(
                        id = cursor.getLong(0),
                        name = cursor.getString(1),
                        type = RecordType.fromDb(cursor.getString(2)),
                        colorHex = cursor.getString(3),
                        sortOrder = cursor.getInt(4)
                    )
                )
            }
        }
        return list
    }

    private fun queryTransactions(): List<TransactionItem> {
        val db = dbHelper.readableDatabase
        val list = mutableListOf<TransactionItem>()
        db.rawQuery(
            """
            SELECT t.id, t.type, t.amount_cents, t.category_id, c.name, c.color_hex, t.tags, t.note, t.source, t.occurred_at
            FROM transactions t
            INNER JOIN categories c ON t.category_id = c.id
            ORDER BY t.occurred_at DESC, t.id DESC
            """.trimIndent(),
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val rawTags = cursor.getString(6) ?: ""
                list.add(
                    TransactionItem(
                        id = cursor.getLong(0),
                        type = RecordType.fromDb(cursor.getString(1)),
                        amountCents = cursor.getLong(2),
                        categoryId = cursor.getLong(3),
                        categoryName = cursor.getString(4),
                        categoryColorHex = cursor.getString(5),
                        tags = rawTags.split(",").map { it.trim() }.filter { it.isNotEmpty() },
                        note = cursor.getString(7) ?: "",
                        source = cursor.getString(8) ?: "MANUAL",
                        occurredAt = cursor.getLong(9)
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
}
