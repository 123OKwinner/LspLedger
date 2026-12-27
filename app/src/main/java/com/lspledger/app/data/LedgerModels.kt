package com.lspledger.app.data

import androidx.compose.runtime.Immutable

enum class RecordType(val dbValue: String, val label: String) {
    EXPENSE("EXPENSE", "支出"),
    INCOME("INCOME", "收入");

    companion object {
        fun fromDb(value: String): RecordType =
            entries.firstOrNull { it.dbValue == value } ?: EXPENSE
    }
}

@Immutable
data class CategoryEntity(
    val id: Long = 0L,
    val name: String,
    val type: RecordType,
    val colorHex: String,
    val iconKey: String = "category",
    val sortOrder: Int = 0
)

@Immutable
data class TransactionItem(
    val id: Long = 0L,
    val type: RecordType,
    val amountCents: Long,
    val categoryId: Long,
    val categoryName: String,
    val categoryColorHex: String,
    val categoryIconKey: String = "category",
    val tags: List<String> = emptyList(),
    val note: String = "",
    val source: String = "MANUAL",
    val occurredAt: Long = System.currentTimeMillis()
)

@Immutable
data class CategoryStat(
    val categoryId: Long,
    val categoryName: String,
    val colorHex: String,
    val iconKey: String = "category",
    val totalCents: Long,
    val count: Int,
    val ratio: Float
)

@Immutable
data class DailyStat(
    val dayLabel: String,
    val expenseCents: Long,
    val incomeCents: Long
)

@Immutable
data class RawEventItem(
    val id: Long = 0L,
    val source: String,
    val rawText: String,
    val amountCents: Long?,
    val matchedCategory: String,
    val confidence: Float,
    val status: String,
    val createdAt: Long
)

@Immutable
data class CustomRuleEntity(
    val id: Long = 0L,
    val name: String,
    val pattern: String,
    val isRegex: Boolean = false,
    val recordType: RecordType = RecordType.EXPENSE,
    val targetCategory: String,
    val targetTags: List<String> = emptyList(),
    val priority: Int = 100,
    val enabled: Boolean = true,
    val createdBy: String = "USER",
    val createdAt: Long = System.currentTimeMillis()
)

@Immutable
data class CorrectionLogItem(
    val id: Long = 0L,
    val transactionId: Long?,
    val rawText: String,
    val oldCategory: String,
    val newCategory: String,
    val createdAt: Long
)

fun formatCents(cents: Long): String {
    val negative = cents < 0
    val abs = kotlin.math.abs(cents)
    val yuan = abs / 100
    val fen = abs % 100
    val prefix = if (negative) "-" else ""
    return "$prefix$yuan.${fen.toString().padStart(2, '0')}"
}
