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
    val tags: List<String> = emptyList(),
    val isCustomRule: Boolean = false
)

/**
 * Local rule engine combining:
 * 1. User & AI-authored custom rules (highest priority)
 * 2. AutoAccounting / AutoRule-inspired channel & merchant keyword rules
 * 3. Strict currency extraction (ignoring sender/contact nicknames and timestamps)
 */
class LocalKotlinRuleEngine : RuleEngine {
    override val backendName: String = "Local Kotlin + AutoRule 词典 (Rust Ready)"

    private val currencyPrefixRegex =
        Regex("(?:¥|￥|RMB|人民币)\\s*(\\d{1,7}(?:\\.\\d{1,2})?)(?![A-Za-z0-9])", RegexOption.IGNORE_CASE)
    private val currencySuffixRegex =
        Regex("(?<![A-Za-z0-9.:])(\\d{1,7}(?:\\.\\d{1,2})?)\\s*(?:元|块)")
    private val billVerbAmountRegex =
        Regex("(?:支付|付款|收款|扣款|消费|转账|金额|实付|到账|退款|发出|收入|支出|入账|刷卡)[：:\\s]*(\\d{1,7}(?:\\.\\d{1,2})?)(?![A-Za-z0-9:])")

    override fun evaluateRawBill(
        source: String,
        rawText: String,
        customRules: List<CustomRuleEntity>
    ): RuleMatchResult {
        val text = rawText.trim()
        val lower = text.lowercase()
        val amountCents = extractAmountCents(text)
        val merchant = extractMerchant(text)

        // 1. User / AI custom rules take top priority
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
                    tags = rule.targetTags,
                    isCustomRule = true
                )
            }
        }

        // 2. Expense vs Income direction (inspired by AutoAccounting notice/app rules)
        val bodyLower = text.substringAfter(" | ", text).lowercase()
        val hasExplicitExpense = EXPENSE_INDICATORS.any { bodyLower.contains(it) }
        val hasExplicitIncome = INCOME_INDICATORS.any { bodyLower.contains(it) } &&
            !bodyLower.contains("请收款") &&
            !bodyLower.contains("待收款")

        val isIncome = hasExplicitIncome && !hasExplicitExpense
        val recordType = if (isIncome) RecordType.INCOME else RecordType.EXPENSE

        // 3. Built-in merchant & scenario dictionary (inspired by AutoRule)
        if (isIncome) {
            for (entry in BUILTIN_INCOME_RULES) {
                if (entry.keywords.any { lower.contains(it) }) {
                    return RuleMatchResult(
                        matched = true,
                        category = entry.category,
                        ruleName = entry.ruleName,
                        confidence = entry.confidence,
                        recordType = RecordType.INCOME,
                        amountCents = amountCents,
                        merchant = merchant
                    )
                }
            }
            return RuleMatchResult(
                matched = false,
                category = "其他收入",
                ruleName = null,
                confidence = 0.65f,
                recordType = RecordType.INCOME,
                amountCents = amountCents,
                merchant = merchant
            )
        }

        for (entry in BUILTIN_EXPENSE_RULES) {
            if (entry.keywords.any { lower.contains(it) }) {
                return RuleMatchResult(
                    matched = true,
                    category = entry.category,
                    ruleName = entry.ruleName,
                    confidence = entry.confidence,
                    recordType = RecordType.EXPENSE,
                    amountCents = amountCents,
                    merchant = merchant
                )
            }
        }

        return RuleMatchResult(
            matched = false,
            category = "其他支出",
            ruleName = null,
            confidence = 0.35f,
            recordType = RecordType.EXPENSE,
            amountCents = amountCents,
            merchant = merchant
        )
    }

    private val jsonCentsRegex = Regex("\"(?:amount|recAmount|receiveAmount|total_fee)\"\\s*:\\s*(\\d{1,9})")
    private val jsonYuanFeeRegex = Regex("\"(?:fee|money)\"\\s*:\\s*\"?(\\d{1,7}(?:\\.\\d{1,2})?)\"?")

    private fun extractAmountCents(text: String): Long? {
        // 1. Raw JSON cents fields (e.g. WeChat LuckyMoney "amount":1 or "recAmount":1)
        jsonCentsRegex.find(text)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { cents ->
            if (cents > 0L) return cents
        }
        // 2. Raw JSON fee field: decimal means yuan ("0.01"), integer means fen/cents (1 -> ¥0.01)
        jsonYuanFeeRegex.find(text)?.groupValues?.getOrNull(1)?.let { feeStr ->
            val parsedCents = if (feeStr.contains('.')) {
                ((feeStr.toDoubleOrNull() ?: 0.0) * 100.0).roundToLong()
            } else {
                feeStr.toLongOrNull() ?: 0L
            }
            if (parsedCents > 0L) return parsedCents
        }
        // 3. Standard text / XML currency patterns (prefer body after " | ", fallback to full text without [HEADER])
        val withoutHeader = text.replace(Regex("^\\[[^\\]]+\\]\\s*"), "")
        val searchArea = withoutHeader.substringAfter(" | ", withoutHeader)
        val match = currencyPrefixRegex.find(searchArea)
            ?: currencySuffixRegex.find(searchArea)
            ?: billVerbAmountRegex.find(searchArea)
            ?: currencyPrefixRegex.find(withoutHeader)
            ?: currencySuffixRegex.find(withoutHeader)
            ?: billVerbAmountRegex.find(withoutHeader)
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

    private data class BuiltinRule(
        val ruleName: String,
        val category: String,
        val confidence: Float,
        val keywords: List<String>
    )

    private companion object {
        val EXPENSE_INDICATORS = listOf(
            "微信支付凭证", "支付成功", "付款成功", "已支付", "已付款", "扣款", "自动扣费",
            "免密支付", "扫码付款", "消费", "支出", "刷卡", "代扣", "发红包", "发出红包",
            "转出", "已向", "花呗", "快捷支付", "网上支付"
        )

        val INCOME_INDICATORS = listOf(
            "微信支付收款", "二维码收款", "赞赏码", "已存入零钱", "收款到账", "成功收款",
            "收钱码", "已收款", "收到红包", "领取了", "到账", "入账", "转入",
            "退款", "已退回", "返现", "工资", "薪资", "收益", "分红", "收入"
        )

        val BUILTIN_INCOME_RULES = listOf(
            BuiltinRule("autorule_income_salary", "工资", 0.95f, listOf("工资", "薪资", "发薪", "代发")),
            BuiltinRule("autorule_income_bonus", "奖金", 0.92f, listOf("奖金", "绩效", "补贴", "津贴", "报销")),
            BuiltinRule("autorule_income_invest", "理财", 0.92f, listOf("理财", "收益", "分红", "利息", "基金", "余额宝收益", "零钱通收益")),
            BuiltinRule("autorule_income_redpacket", "红包", 0.90f, listOf("红包", "赞赏", "收款到账", "二维码收款"))
        )

        val BUILTIN_EXPENSE_RULES = listOf(
            BuiltinRule(
                "autorule_food",
                "餐饮",
                0.93f,
                listOf(
                    "美团", "饿了么", "瑞幸", "星巴克", "肯德基", "麦当劳", "蜜雪冰城", "霸王茶姬",
                    "喜茶", "奈雪", "茶百道", "古茗", "库迪", "海底捞", "必胜客", "汉堡王", "绝味",
                    "周黑鸭", "沙县", "拉面", "烧烤", "火锅", "奶茶", "咖啡", "餐饮", "食堂",
                    "快餐", "外卖", "早餐", "夜宵", "面包", "烘焙", "蛋糕", "水果", "百果园", "鲜丰"
                )
            ),
            BuiltinRule(
                "autorule_transport",
                "交通",
                0.92f,
                listOf(
                    "滴滴", "高德打车", "曹操出行", "t3出行", "哈啰", "青桔", "美团单车", "地铁",
                    "公交", "乘车码", "12306", "铁路", "火车", "高铁", "机票", "航空", "携程",
                    "飞猪", "去哪儿", "加油", "中石油", "中石化", "充电桩", "特来电", "星星充电",
                    "高速", "etc", "停车", "泊车", "出行"
                )
            ),
            BuiltinRule(
                "autorule_shopping",
                "购物",
                0.90f,
                listOf(
                    "淘宝", "天猫", "京东", "拼多多", "抖音商城", "唯品会", "得物", "闲鱼",
                    "小米商城", "apple", "山姆", "盒马", "永辉", "大润发", "沃尔玛", "胖东来",
                    "罗森", "全家", "7-11", "美宜佳", "便利店", "超市", "屈臣氏", "名创优品",
                    "优衣库", "迪卡侬", "无印良品", "百货"
                )
            ),
            BuiltinRule(
                "autorule_housing",
                "居住",
                0.92f,
                listOf(
                    "水费", "电费", "燃气", "物业", "房租", "宽带", "中国移动", "中国联通",
                    "中国电信", "话费", "流量", "供暖", "暖气", "国网", "南方电网"
                )
            ),
            BuiltinRule(
                "autorule_entertainment",
                "娱乐",
                0.90f,
                listOf(
                    "电影", "猫眼", "淘票票", "网易云音乐", "qq音乐", "哔哩哔哩", "b站",
                    "爱奇艺", "腾讯视频", "优酷", "芒果tv", "steam", "腾讯充值", "网易游戏",
                    "米哈游", "ktv", "剧本杀", "网吧", "健身", "keep", "会员"
                )
            ),
            BuiltinRule(
                "autorule_medical",
                "医疗",
                0.91f,
                listOf("医院", "诊所", "药房", "药店", "挂号", "体检", "口腔", "牙科", "医保", "买药", "京东健康")
            ),
            BuiltinRule(
                "autorule_study",
                "学习",
                0.90f,
                listOf("书店", "当当", "微信读书", "得到", "极客时间", "课程", "培训", "考试", "报名费", "文具", "打印", "chatgpt", "openai", "claude", "github")
            )
        )
    }
}
