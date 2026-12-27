package com.lspledger.app.engine

import com.lspledger.app.data.AiConfig
import com.lspledger.app.data.CategoryEntity
import com.lspledger.app.data.CorrectionLogItem
import com.lspledger.app.data.CustomRuleEntity
import com.lspledger.app.data.RecordType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

sealed class AiRuleResult {
    data class Success(val rules: List<CustomRuleEntity>) : AiRuleResult()
    data class Failure(val message: String) : AiRuleResult()
}

/**
 * OpenAI-compatible HTTP client (zero external dependency) with a structured system prompt
 * tailored for LspLedger's local RuleEngine (WeChat WCDB/NetScene, Alipay Sync, Notifications).
 */
object AiRuleGenerator {

    private val SYSTEM_PROMPT = """
        你是本地自动记账软件 LspLedger 的规则工程师。你的任务是将原始支付消息（可能来自微信 WCDB XML、微信红包/转账 JSON、支付宝同步 JSON 或系统通知）抽象为高复用、零误伤的本地匹配规则。
        
        本地规则引擎执行逻辑：
        - 当 isRegex=false 时，执行不区分大小写的子串包含匹配（rawText.contains(pattern, ignoreCase=true)）。
        - 当 isRegex=true 时，执行 Java/Kotlin 正则匹配（Regex(pattern, IGNORE_CASE).containsMatchIn(rawText)）。
        - 自定义/AI 规则优先级高于内置词典。
        
        编写规则必须严格遵守：
        1. 只输出严格合法的纯 JSON 对象，不要 Markdown 代码块，不要任何解释文字。
        2. pattern 绝对不能包含具体金额、日期、时间、订单号或随机流水号，必须提取稳定的商户名、收付款方、业务场景或固定 XML/JSON 特征词。
        3. 单一稳定商户优先用 isRegex=false（如 "瑞幸咖啡"、"山姆会员"）；需要同时匹配多个别名或区分收支方向时再用简洁正则（如 "微信转账支付.*房东|房租"）。
        4. 准确区分收支方向：支出（isSend=1 / 支付 / 付款 / 扣款 / 消费 / 发红包 / 转出）填 "EXPENSE"；收入（收到红包 / 已收款 / 到账 / 退款 / 工资 / 收益）填 "INCOME"。
        5. targetCategory 必须严格从用户提供的现有分类中选择一个，不可编造不存在的分类名。
        6. targetTags 给出 1~2 个简短中文标签（可选）。
        
        输出 JSON 格式示例：
        {"rules":[{"name":"瑞幸咖啡-餐饮","pattern":"瑞幸咖啡","isRegex":false,"recordType":"EXPENSE","targetCategory":"餐饮","targetTags":["咖啡"]}]}
    """.trimIndent()

    suspend fun generateRuleForSample(
        config: AiConfig,
        rawText: String,
        categories: List<CategoryEntity>,
        recentCorrections: List<CorrectionLogItem>
    ): AiRuleResult = withContext(Dispatchers.IO) {
        if (!config.isConfigured) {
            return@withContext AiRuleResult.Failure("请先在「AI 接口配置」中填写 Base URL、模型名和 API Key")
        }

        val expenseCats = categories.filter { it.type == RecordType.EXPENSE }.joinToString("、") { it.name }
        val incomeCats = categories.filter { it.type == RecordType.INCOME }.joinToString("、") { it.name }
        val habitText = if (recentCorrections.isEmpty()) {
            "暂无历史纠偏记录"
        } else {
            recentCorrections.take(8).joinToString("\n") {
                "- 样本「${it.rawText.take(45)}」：用户将「${it.oldCategory}」改为「${it.newCategory}」"
            }
        }
        val userPref = config.customHabitPrompt.ifBlank { "无额外偏好说明" }

        val prompt = """
            请根据下面这条原始捕获消息，为我生成 1 条最合适的本地匹配规则：
            
            【原始捕获消息】
            ${rawText.take(1200)}
            
            【我的现有支出分类】$expenseCats
            【我的现有收入分类】$incomeCats
            【我的个人记账习惯补充】$userPref
            【近期手动纠偏记录】
            $habitText
        """.trimIndent()

        requestRulesFromLlm(config, prompt)
    }

    suspend fun generateRulesFromHabits(
        config: AiConfig,
        categories: List<CategoryEntity>,
        recentCorrections: List<CorrectionLogItem>
    ): AiRuleResult = withContext(Dispatchers.IO) {
        if (!config.isConfigured) {
            return@withContext AiRuleResult.Failure("请先在「AI 接口配置」中填写 Base URL、模型名和 API Key")
        }
        if (recentCorrections.isEmpty() && config.customHabitPrompt.isBlank()) {
            return@withContext AiRuleResult.Failure("暂无手动纠偏记录或个人习惯说明（在弹窗改过分类或在 AI 配置里写下习惯后再试）")
        }

        val expenseCats = categories.filter { it.type == RecordType.EXPENSE }.joinToString("、") { it.name }
        val incomeCats = categories.filter { it.type == RecordType.INCOME }.joinToString("、") { it.name }
        val habitText = if (recentCorrections.isEmpty()) {
            "暂无纠偏记录"
        } else {
            recentCorrections.take(15).joinToString("\n") {
                "- 样本「${it.rawText.take(50)}」：用户将「${it.oldCategory}」改为「${it.newCategory}」"
            }
        }
        val userPref = config.customHabitPrompt.ifBlank { "无" }

        val prompt = """
            请分析我的手动纠偏记录与个人习惯说明，总结出 1 到 3 条最实用的本地自动分类规则：
            
            【我的现有支出分类】$expenseCats
            【我的现有收入分类】$incomeCats
            【我的个人记账习惯补充】$userPref
            【近期手动纠偏记录】
            $habitText
        """.trimIndent()

        requestRulesFromLlm(config, prompt)
    }

    private fun requestRulesFromLlm(config: AiConfig, userPrompt: String): AiRuleResult {
        return try {
            val endpoint = "${config.baseUrl.trimEnd('/')}/chat/completions"
            val parsedUrl = URL(endpoint)
            val isLocalHost = parsedUrl.host in setOf("127.0.0.1", "localhost") ||
                parsedUrl.host.startsWith("192.168.") ||
                parsedUrl.host.startsWith("10.")
            if (!parsedUrl.protocol.equals("https", ignoreCase = true) && !isLocalHost) {
                return AiRuleResult.Failure("安全拦截：公网 AI 接口必须使用 https:// 以防 API Key 明文泄露")
            }
            val conn = (parsedUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Authorization", "Bearer ${config.apiKey}")
            }

            val payload = JSONObject().apply {
                put("model", config.model)
                put("temperature", 0.15)
                put(
                    "messages",
                    JSONArray().apply {
                        put(JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
                        put(JSONObject().put("role", "user").put("content", userPrompt))
                    }
                )
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            conn.disconnect()

            if (code !in 200..299) {
                return AiRuleResult.Failure("AI 接口返回 HTTP $code：${body.take(120)}")
            }

            val content = JSONObject(body)
                .getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
                .trim()

            parseRulesJson(content)
        } catch (t: Throwable) {
            AiRuleResult.Failure("请求 AI 失败：${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun parseRulesJson(rawContent: String): AiRuleResult {
        val cleaned = rawContent
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val startIdx = cleaned.indexOf('{')
        val endIdx = cleaned.lastIndexOf('}')
        if (startIdx < 0 || endIdx <= startIdx) {
            return AiRuleResult.Failure("AI 返回内容不是有效 JSON：${cleaned.take(80)}")
        }

        val json = JSONObject(cleaned.substring(startIdx, endIdx + 1))
        val array = json.optJSONArray("rules") ?: return AiRuleResult.Failure("JSON 缺少 rules 字段")
        val parsed = mutableListOf<CustomRuleEntity>()

        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val name = item.optString("name").trim()
            val pattern = item.optString("pattern").trim()
            val isRegex = item.optBoolean("isRegex", false)
            val recordType = RecordType.fromDb(item.optString("recordType", "EXPENSE"))
            val targetCategory = item.optString("targetCategory").trim()
            val tagsArr = item.optJSONArray("targetTags")
            val tags = mutableListOf<String>()
            if (tagsArr != null) {
                for (j in 0 until tagsArr.length()) {
                    val t = tagsArr.optString(j).trim()
                    if (t.isNotEmpty()) tags.add(t)
                }
            }

            if (name.isEmpty() || pattern.isEmpty() || targetCategory.isEmpty()) continue
            if (isRegex && runCatching { Regex(pattern) }.isFailure) continue

            parsed.add(
                CustomRuleEntity(
                    name = name,
                    pattern = pattern,
                    isRegex = isRegex,
                    recordType = recordType,
                    targetCategory = targetCategory,
                    targetTags = tags,
                    priority = 50,
                    enabled = true,
                    createdBy = "AI"
                )
            )
        }

        return if (parsed.isEmpty()) {
            AiRuleResult.Failure("AI 未生成可用规则，请重试")
        } else {
            AiRuleResult.Success(parsed)
        }
    }
}
