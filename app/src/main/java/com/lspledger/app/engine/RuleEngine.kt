package com.lspledger.app.engine

/**
 * Rule engine abstraction.
 *
 * Currently runs on a pure-Kotlin local implementation so the app builds and runs
 * without requiring the Rust toolchain. Once `rust-core` is compiled via `cargo-ndk`,
 * a JNI implementation can be swapped in behind this interface.
 */
interface RuleEngine {
    val backendName: String
    fun evaluateRawBill(source: String, rawText: String): RuleMatchResult
}

data class RuleMatchResult(
    val matched: Boolean,
    val category: String = "未分类",
    val ruleName: String? = null
)

class LocalKotlinRuleEngine : RuleEngine {
    override val backendName: String = "Local Kotlin (Rust Core Ready)"

    override fun evaluateRawBill(source: String, rawText: String): RuleMatchResult {
        val text = rawText.lowercase()
        return when {
            text.contains("美团") || text.contains("饿了么") || text.contains("餐饮") ->
                RuleMatchResult(true, "餐饮", "builtin_food")
            text.contains("滴滴") || text.contains("地铁") || text.contains("出行") ->
                RuleMatchResult(true, "交通", "builtin_transport")
            else -> RuleMatchResult(false)
        }
    }
}
