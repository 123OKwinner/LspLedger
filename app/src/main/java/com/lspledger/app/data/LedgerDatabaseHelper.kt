package com.lspledger.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Pure SQLite database helper for LspLedger.
 *
 * Uses a clean, standard SQLite schema (no Room metadata hash) so future Rust `rusqlite`
 * or SQLCipher modules can read/write the exact same database file seamlessly.
 */
class LedgerDatabaseHelper(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DB_NAME,
    null,
    DB_VERSION
) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE categories (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                type TEXT NOT NULL,
                color_hex TEXT NOT NULL,
                sort_order INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE transactions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                type TEXT NOT NULL,
                amount_cents INTEGER NOT NULL,
                category_id INTEGER NOT NULL,
                tags TEXT NOT NULL DEFAULT '',
                note TEXT NOT NULL DEFAULT '',
                source TEXT NOT NULL DEFAULT 'MANUAL',
                occurred_at INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                FOREIGN KEY(category_id) REFERENCES categories(id) ON DELETE RESTRICT
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE correction_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                transaction_id INTEGER,
                raw_text TEXT NOT NULL DEFAULT '',
                old_category TEXT NOT NULL DEFAULT '',
                new_category TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL("CREATE INDEX idx_tx_occurred_at ON transactions(occurred_at DESC)")
        db.execSQL("CREATE INDEX idx_tx_type ON transactions(type)")

        createRawEventsTable(db)
        createCustomRulesTable(db)
        seedDefaultCategories(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createRawEventsTable(db)
        }
        if (oldVersion < 3) {
            createCustomRulesTable(db)
        }
    }

    private fun createCustomRulesTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS custom_rules (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                pattern TEXT NOT NULL,
                is_regex INTEGER NOT NULL DEFAULT 0,
                record_type TEXT NOT NULL DEFAULT 'EXPENSE',
                target_category TEXT NOT NULL,
                target_tags TEXT NOT NULL DEFAULT '',
                priority INTEGER NOT NULL DEFAULT 100,
                enabled INTEGER NOT NULL DEFAULT 1,
                created_by TEXT NOT NULL DEFAULT 'USER',
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_rules_priority ON custom_rules(priority ASC, id DESC)")
    }

    private fun createRawEventsTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS raw_events (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                source TEXT NOT NULL,
                raw_text TEXT NOT NULL,
                amount_cents INTEGER,
                matched_category TEXT NOT NULL DEFAULT '',
                confidence REAL NOT NULL DEFAULT 0.0,
                status TEXT NOT NULL DEFAULT 'CAPTURED',
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_raw_created_at ON raw_events(created_at DESC)")
    }

    private fun seedDefaultCategories(db: SQLiteDatabase) {
        val defaults = listOf(
            Triple("餐饮", RecordType.EXPENSE, "#FF6B6B"),
            Triple("交通", RecordType.EXPENSE, "#4D96FF"),
            Triple("购物", RecordType.EXPENSE, "#FF9F43"),
            Triple("居住", RecordType.EXPENSE, "#6C5CE7"),
            Triple("娱乐", RecordType.EXPENSE, "#00B894"),
            Triple("医疗", RecordType.EXPENSE, "#E84393"),
            Triple("学习", RecordType.EXPENSE, "#0984E3"),
            Triple("其他支出", RecordType.EXPENSE, "#636E72"),
            Triple("工资", RecordType.INCOME, "#00B894"),
            Triple("奖金", RecordType.INCOME, "#00CEC9"),
            Triple("理财", RecordType.INCOME, "#0984E3"),
            Triple("红包", RecordType.INCOME, "#FF7675"),
            Triple("其他收入", RecordType.INCOME, "#636E72")
        )
        defaults.forEachIndexed { index, (name, type, color) ->
            val values = ContentValues().apply {
                put("name", name)
                put("type", type.dbValue)
                put("color_hex", color)
                put("sort_order", index)
            }
            db.insert("categories", null, values)
        }
    }

    companion object {
        const val DB_NAME = "lspledger.db"
        const val DB_VERSION = 3
    }
}
