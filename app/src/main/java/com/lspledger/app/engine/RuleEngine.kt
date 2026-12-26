package com.lspledger.app.engine

import com.lspledger.app.data.CustomRuleEntity
import com.lspledger.app.data.RecordType
import kotlin.math.roundToLong

interface RuleEngine {
    val backendName: String
    fun evaluateRawBill(
        source: String,
        rawText: String,
        customRules: List<CustomRuleEntity> = emptyList()
    ): RuleMatchResult
}

data class RuleMatchResult(
    val matched: Boolean,
    val category: String = "其他支出",
    val ruleName: String? = null,
    val confidence: Float = 0f,
    val recordType: RecordType = RecordType.EXPENSE,
    val amountCents: Long? = null,
    val merchant: String = "",
    val tags: List<String> = emptyList()
)

class LocalKotlinRuleEngine : RuleEngine {
    override val backendName: String = "Local Kotlin + Custom Rules (Rust Ready)"

    // Strict currency patterns: never match bare numbers inside usernames (e.g. "123RAD") or timestamps (e.g. "22:39")
    private val currencyPrefixRegex = Regex("(?:¥|￥|RMB|人民币)\\s*(\\d{1,7}(?:\\.\\d{1,2})?)(?![A-Za-z0-9])", RegexOption.IGNORE_CASE)
    private val currencySuffixRegex = Regex("(?<![A-Za-z0-9.:])(\\d{1,7}(?:\\.\\d{1,2})?)\\s*(?:元|块)")
    private val billVerbAmountRegex = Regex("(?:支付|付款|收款|扣款|消费|转账|金额|实付|到账|退款|发出)[：:\\s]*(\\d{1,7}(?:\\.\\d{1,2})?)(?![A-Za-z0-9:])")

    override fun evaluateRawBill(
        source: String,
        rawText: String,
        customRules: List<CustomRuleEntity>
    ): RuleMatchResult {
        val text = rawText.trim()
        val lower = text.lowercase()
        val amountCents = extractAmountCents(text)
        val merchant = extractMerchant(text)

        // 1. Evaluate user / AI-authored custom rules first (highest priority)
        for (rule in customRules) {
            if (!rule.enabled || rule.pattern.isBlank()) continue
            val isHit = if (rule.isRegex) {
                runCatching { Regex(rule.pattern, RegexOption.IGNORE_CASE).containsMatchIn(text) }
                    .getOrDefault(false)
            } else {
                lower.contains(rule.pattern.lowercase())
            }
            if (isHit) {
                return RuleMatchResult(
                    matched = true,
                    category = rule.targetCategory,
                    ruleName = "${rule.createdBy}:${rule.name}",
                    confidence = 0.96f,
                    recordType = rule.recordType,
                    amountCents = amountCents,
                    merchant = merchant,
                    tags = rule.targetTags
                )
            }
        }

        // 2. Determine EXPENSE vs INCOME carefully (explicit expense verbs take precedence over generic "红包")
        val hasExplicitExpense = lower.contains("支付") || lower.contains("付款") ||
            lower.contains("扣款") || lower.contains("消费") || lower.contains("发红包") ||
            lower.contains("发出红包") || lower.contains("转出") || lower.contains("已向")
        val hasExplicitIncome = lower.contains("已收款") || lower.contains("收款到账") ||
            lower.contains("收到红包") || lower.contains("收入") || lower.contains("到账") ||
            lower.contains("退款") || lower.contains("工资") || lower.contains("薪资") ||
            (lower.contains("收款") && !lower.contains("请收款"))

        val isIncome = hasExplicitIncome && !hasExplicitExpense
        val recordType = if (isIncome) RecordType.INCOME else RecordType.EXPENSE

        val (matched, category, ruleName, confidence) = when {
            isIncome && lower.contains("红包") ->
                Quad(true, "红包", "builtin_income_redpacket", 0.92f)
            isIncome && (lower.contains("工资") || lower.contains("薪资")) ->
                Quad(true, "工资", "builtin_income_salary", 0.95f)
            isIncome ->
                Quad(true, "其他收入", "builtin_income_generic", 0.72f)
            lower.contains("美团") || lower.contains("饿了么") || lower.contains("餐饮") ||
                lower.contains("奶茶") || lower.contains("咖啡") || lower.contains("瑞幸") ||
                lower.contains("肯德基") || lower.contains("麦当劳") || lower.contains("星巴克") ->
                Quad(true, "餐饮", "builtin_food", 0.93f)
            lower.contains("滴滴") || lower.contains("高德打车") || lower.contains("地铁") ||
                lower.contains("公交") || lower.contains("12306") || lower.contains("出行") ->
                Quad(true, "交通", "builtin_transport", 0.92f)
            lower.contains("淘宝") || lower.contains("京东") || lower.contains("拼多多") ||
                lower.contains("天猫") || lower.contains("超市") || lower.contains("便利店") ->
                Quad(true, "购物", "builtin_shopping", 0.90f)
            lower.contains("水费") || lower.contains("电费") || lower.contains("燃气") ||
                lower.contains("房租") || lower.contains("物业") ->
                Quad(true, "居住", "builtin_housing", 0.92f)
            lower.contains("医院") || lower.contains("药房") || lower.contains("挂号") ->
                Quad(true, "医疗", "builtin_medical", 0.90f)
            else ->
                Quad(false, "其他支出", null, 0.35f)
        }

        return RuleMatchResult(
            matched = matched,
            category = category,
            ruleName = ruleName,
            confidence = confidence,
            recordType = recordType,
            amountCents = amountCents,
            merchant = merchant
        )
    }

    private fun extractAmountCents(text: String): Long? {
        // Ignore the sender/title prefix before " | " when extracting amounts so contact names like "123RAD" are never matched
        val searchArea = text.substringAfter(" | ", text)
        val match = currencyPrefixRegex.find(searchArea)
            ?: currencySuffixRegex.find(searchArea)
            ?: billVerbAmountRegex.find(searchArea)
            ?: return null
        val yuan = match.groupValues.getOrNull(1)?.toDoubleOrNull() ?: return null
        if (yuan <= 0.0) return null
        return (yuan * 100.0).roundToLong()
    }

    private fun extractMerchant(text: String): String {
        val cleaned = text
            .replace(Regex("[\r\n]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (cleaned.length > 36) cleaned.take(36) + "…" else cleaned
    }

    private data class Quad(
        val matched: Boolean,
        val category: String,
        val ruleName: String?,
        val confidence: Float
    )
}
