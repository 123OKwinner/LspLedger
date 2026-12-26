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
 * OpenAI-compatible HTTP client (zero external library dependency) that asks an LLM
 * to author reusable local rules from raw bill samples or the user's correction history.
 */
object AiRuleGenerator {

    suspend fun generateRuleForSample(
        config: AiConfig,
        rawText: String,
        categories: List<CategoryEntity>,
        recentCorrections: List<CorrectionLogItem>
    ): AiRuleResult = withContext(Dispatchers.IO) {
        if (!config.isConfigured) {
            return@withContext AiRuleResult.Failure("请先在下方配置 AI 接口地址、模型和 API Key")
        }

        val expenseCats = categories.filter { it.type == RecordType.EXPENSE }.map { it.name }.joinToString("、")
        val incomeCats = categories.filter { it.type == RecordType.INCOME }.map { it.name }.joinToString("、")
        val habitText = if (recentCorrections.isEmpty()) {
            "暂无历史纠偏记录"
        } else {
            recentCorrections.take(8).joinToString("\n") {
                "- 文本「${it.rawText.take(40)}」：用户把「${it.oldCategory}」改成了「${it.newCategory}」"
            }
        }

        val prompt = """
            你是本地记账软件 LspLedger 的规则工程师。请根据下面这条原始账单文本和用户习惯，编写 1 条高质量的本地匹配规则，以便以后同类消费可以离线毫秒级自动分类。
            
            原始账单文本：
            $rawText
            
            用户现有支出分类：$expenseCats
            用户现有收入分类：$incomeCats
            用户近期手动纠偏习惯：
            $habitText
            
            要求：
            1. 只返回纯 JSON 对象（不要 Markdown 代码块、不要多余解释），格式如下：
               {"rules":[{"name":"规则名","pattern":"关键词或正则","isRegex":false,"recordType":"EXPENSE","targetCategory":"分类名","targetTags":["标签1"]}]}
            2. pattern 优先提取商户核心关键词（isRegex=false），必要时再使用正则（isRegex=true），避免匹配具体金额或日期。
            3. targetCategory 必须从用户现有分类中选择。
            4. recordType 只能是 "EXPENSE" 或 "INCOME"。
        """.trimIndent()

        requestRulesFromLlm(config, prompt)
    }

    suspend fun generateRulesFromHabits(
        config: AiConfig,
        categories: List<CategoryEntity>,
        recentCorrections: List<CorrectionLogItem>
    ): AiRuleResult = withContext(Dispatchers.IO) {
        if (!config.isConfigured) {
            return@withContext AiRuleResult.Failure("请先在下方配置 AI 接口地址、模型和 API Key")
        }
        if (recentCorrections.isEmpty()) {
            return@withContext AiRuleResult.Failure("还没有手动纠偏记录（在悬浮窗切换分类确认入账后会自动积累习惯）")
        }

        val expenseCats = categories.filter { it.type == RecordType.EXPENSE }.map { it.name }.joinToString("、")
        val incomeCats = categories.filter { it.type == RecordType.INCOME }.map { it.name }.joinToString("、")
        val habitText = recentCorrections.take(15).joinToString("\n") {
            "- 文本「${it.rawText.take(50)}」：用户把「${it.oldCategory}」改成了「${it.newCategory}」"
        }

        val prompt = """
            你是本地记账软件 LspLedger 的规则工程师。请分析用户最近的手动纠偏记录，总结用户的个人记账习惯，生成 1 到 3 条最实用的本地自动分类规则。
            
            用户现有支出分类：$expenseCats
            用户现有收入分类：$incomeCats
            用户近期纠偏记录：
            $habitText
            
            要求：
            1. 只返回纯 JSON 对象，格式如下：
               {"rules":[{"name":"规则名","pattern":"关键词或正则","isRegex":false,"recordType":"EXPENSE","targetCategory":"分类名","targetTags":["习惯规则"]}]}
            2. pattern 不要包含具体金额，只提取稳定的商户或场景关键词。
            3. targetCategory 必须从用户现有分类中选择。
        """.trimIndent()

        requestRulesFromLlm(config, prompt)
    }

    private fun requestRulesFromLlm(config: AiConfig, userPrompt: String): AiRuleResult {
        return try {
            val endpoint = "${config.baseUrl.trimEnd('/')}/chat/completions"
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Authorization", "Bearer ${config.apiKey}")
            }

            val payload = JSONObject().apply {
                put("model", config.model)
                put("temperature", 0.2)
                put(
                    "messages",
                    JSONArray().apply {
                        put(JSONObject().put("role", "system").put("content", "You output strict JSON only."))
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
