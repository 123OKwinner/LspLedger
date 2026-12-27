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
                icon_key TEXT NOT NULL DEFAULT 'category',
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
        createBgePrototypesTable(db)
        seedDefaultCategories(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createRawEventsTable(db)
        }
        if (oldVersion < 3) {
            createCustomRulesTable(db)
        }
        if (oldVersion < 4) {
            runCatching {
                db.execSQL("ALTER TABLE categories ADD COLUMN icon_key TEXT NOT NULL DEFAULT 'category'")
            }
            backfillDefaultCategoryIcons(db)
        }
        if (oldVersion < 5) {
            migrateDefaultCategoryColorsToMorandi(db)
        }
        if (oldVersion < 6) {
            restoreVibrantCategoryColors(db)
        }
        if (oldVersion < 7) {
            createBgePrototypesTable(db)
        }
    }

    private fun restoreVibrantCategoryColors(db: SQLiteDatabase) {
        val mapping = mapOf(
            "餐饮" to "#FF6B6B",
            "交通" to "#4D96FF",
            "购物" to "#FF9F43",
            "居住" to "#6C5CE7",
            "娱乐" to "#00B894",
            "医疗" to "#E84393",
            "学习" to "#0984E3",
            "其他支出" to "#636E72",
            "工资" to "#00B894",
            "奖金" to "#00CEC9",
            "理财" to "#0984E3",
            "红包" to "#FF7675",
            "其他收入" to "#636E72"
        )
        mapping.forEach { (name, colorHex) ->
            val cv = ContentValues().apply { put("color_hex", colorHex) }
            db.update("categories", cv, "name = ?", arrayOf(name))
        }
    }

    private fun migrateDefaultCategoryColorsToMorandi(db: SQLiteDatabase) {
        val colorMapping = mapOf(
            "餐饮" to "#D47A5E",
            "交通" to "#5E89B3",
            "购物" to "#C6955A",
            "居住" to "#7E74A6",
            "娱乐" to "#5B9784",
            "医疗" to "#BE6E86",
            "学习" to "#4E7E96",
            "其他支出" to "#7D8696",
            "工资" to "#4A9378",
            "奖金" to "#5496A0",
            "理财" to "#597BB2",
            "红包" to "#C86464",
            "其他收入" to "#748494"
        )
        colorMapping.forEach { (name, colorHex) ->
            val cv = ContentValues().apply { put("color_hex", colorHex) }
            db.update("categories", cv, "name = ?", arrayOf(name))
        }
    }

    private fun backfillDefaultCategoryIcons(db: SQLiteDatabase) {
        val mapping = mapOf(
            "餐饮" to "restaurant",
            "交通" to "transit",
            "购物" to "shopping",
            "居住" to "home",
            "娱乐" to "entertainment",
            "医疗" to "medical",
            "学习" to "study",
            "其他支出" to "other_expense",
            "工资" to "salary",
            "奖金" to "bonus",
            "理财" to "invest",
            "红包" to "redpacket",
            "其他收入" to "savings"
        )
        mapping.forEach { (name, iconKey) ->
            val cv = ContentValues().apply { put("icon_key", iconKey) }
            db.update("categories", cv, "name = ?", arrayOf(name))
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

    private fun createBgePrototypesTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS bge_prototypes (
                category_name TEXT NOT NULL,
                record_type TEXT NOT NULL,
                sample_count INTEGER NOT NULL DEFAULT 0,
                sum_vector BLOB NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY (category_name, record_type)
            )
            """.trimIndent()
        )
    }

    private data class DefaultCat(
        val name: String,
        val type: RecordType,
        val colorHex: String,
        val iconKey: String
    )

    private fun seedDefaultCategories(db: SQLiteDatabase) {
        val defaults = listOf(
            DefaultCat("餐饮", RecordType.EXPENSE, "#FF6B6B", "restaurant"),
            DefaultCat("交通", RecordType.EXPENSE, "#4D96FF", "transit"),
            DefaultCat("购物", RecordType.EXPENSE, "#FF9F43", "shopping"),
            DefaultCat("居住", RecordType.EXPENSE, "#6C5CE7", "home"),
            DefaultCat("娱乐", RecordType.EXPENSE, "#00B894", "entertainment"),
            DefaultCat("医疗", RecordType.EXPENSE, "#E84393", "medical"),
            DefaultCat("学习", RecordType.EXPENSE, "#0984E3", "study"),
            DefaultCat("其他支出", RecordType.EXPENSE, "#636E72", "other_expense"),
            DefaultCat("工资", RecordType.INCOME, "#00B894", "salary"),
            DefaultCat("奖金", RecordType.INCOME, "#00CEC9", "bonus"),
            DefaultCat("理财", RecordType.INCOME, "#0984E3", "invest"),
            DefaultCat("红包", RecordType.INCOME, "#FF7675", "redpacket"),
            DefaultCat("其他收入", RecordType.INCOME, "#636E72", "savings")
        )
        defaults.forEachIndexed { index, cat ->
            val values = ContentValues().apply {
                put("name", cat.name)
                put("type", cat.type.dbValue)
                put("color_hex", cat.colorHex)
                put("icon_key", cat.iconKey)
                put("sort_order", index)
            }
            db.insert("categories", null, values)
        }
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        // Ensure auto-created '房租' category doesn't collide with '购物' (#FF9F43)
        db.execSQL("UPDATE categories SET color_hex = '#6C5CE7' WHERE name = '房租' AND color_hex = '#FF9F43'")
    }

    companion object {
        const val DB_NAME = "lspledger.db"
        const val DB_VERSION = 7
    }
}
