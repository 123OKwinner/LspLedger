package com.lspledger.app.ui

import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lspledger.app.data.AiConfig
import com.lspledger.app.data.CategoryEntity
import com.lspledger.app.data.CorrectionLogItem
import com.lspledger.app.data.CustomRuleEntity
import com.lspledger.app.data.LocalAiBackend
import com.lspledger.app.data.RawEventItem
import com.lspledger.app.data.RecordType
import com.lspledger.app.data.formatCents
import com.lspledger.app.engine.AiRuleGenerator
import com.lspledger.app.engine.AiRuleResult
import com.lspledger.app.engine.LocalKotlinRuleEngine
import com.lspledger.app.engine.LocalSlmEngine
import com.lspledger.app.ipc.BillIngestProvider
import com.lspledger.app.overlay.FloatingConfirmService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun RulesAiSection(
    ruleEngine: LocalKotlinRuleEngine,
    aiConfig: AiConfig,
    localSlmEnabled: Boolean,
    slmPriorityFirst: Boolean,
    localAiBackend: LocalAiBackend,
    categories: List<CategoryEntity>,
    customRules: List<CustomRuleEntity>,
    rawEvents: List<RawEventItem>,
    correctionLogs: List<CorrectionLogItem>,
    onToggleLocalSlm: (Boolean) -> Unit,
    onToggleSlmPriority: (Boolean) -> Unit,
    onChangeLocalAiBackend: (LocalAiBackend) -> Unit,
    onSaveAiConfig: (baseUrl: String, model: String, apiKey: String, habitPrompt: String) -> Unit,
    onAddRule: (CustomRuleEntity) -> Unit,
    onToggleRule: (Long, Boolean) -> Unit,
    onDeleteRule: (Long) -> Unit,
    onRefreshAll: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var testBillInput by remember { mutableStateOf("美团外卖支付 28.50 元") }
    var lastDispatchResult by remember { mutableStateOf<String?>(null) }

    var showAiConfigEditor by remember { mutableStateOf(false) }
    var baseUrlInput by remember(aiConfig) { mutableStateOf(aiConfig.baseUrl) }
    var modelInput by remember(aiConfig) { mutableStateOf(aiConfig.model) }
    var apiKeyInput by remember(aiConfig) { mutableStateOf(aiConfig.apiKey) }
    var habitPromptInput by remember(aiConfig) { mutableStateOf(aiConfig.customHabitPrompt) }

    var showManualRuleForm by remember { mutableStateOf(false) }
    var manualName by remember { mutableStateOf("") }
    var manualPattern by remember { mutableStateOf("") }
    var manualCategory by remember { mutableStateOf("餐饮") }
    var manualTypeIdx by remember { mutableIntStateOf(0) }

    var aiLoading by remember { mutableStateOf(false) }
    var aiStatusMsg by remember { mutableStateOf<String?>(null) }
    var draftRules by remember { mutableStateOf<List<CustomRuleEntity>>(emptyList()) }
    var expandedEventId by remember { mutableStateOf<Long?>(null) }
    var showAllEvents by remember { mutableStateOf(false) }
    var slmRunningEventId by remember { mutableStateOf<Long?>(null) }

    fun showTip(msg: String) {
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    fun triggerAiForSample(sample: String) {
        if (!aiConfig.isConfigured) {
            showAiConfigEditor = true
            aiStatusMsg = "未配置 AI 接口：请先在上方「AI 接口配置」中填写 API Key 并保存"
            showTip("请先在顶部展开「AI 接口配置」填写 API Key")
            return
        }
        scope.launch {
            aiLoading = true
            aiStatusMsg = "正在请求 AI 分析样本并编写本地规则..."
            showTip("正在请求 AI 生成本地规则...")
            draftRules = emptyList()
            when (val res = AiRuleGenerator.generateRuleForSample(aiConfig, sample, categories, correctionLogs)) {
                is AiRuleResult.Success -> {
                    draftRules = res.rules
                    aiStatusMsg = "AI 已生成 ${res.rules.size} 条本地规则，请预览后点击确认启用"
                    showTip("AI 已生成 ${res.rules.size} 条规则，请上滑预览确认")
                }
                is AiRuleResult.Failure -> {
                    aiStatusMsg = res.message
                    showTip(res.message)
                }
            }
            aiLoading = false
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 0. On-Device Local AI Models (Plan B Semantic / Plan C Qwen2.5-0.5B)
        LocalSlmCard(
            localSlmEnabled = localSlmEnabled,
            slmPriorityFirst = slmPriorityFirst,
            localAiBackend = localAiBackend,
            onToggleLocalSlm = onToggleLocalSlm,
            onToggleSlmPriority = onToggleSlmPriority,
            onChangeLocalAiBackend = onChangeLocalAiBackend
        )

        // 1. AI Config Card
        SmallTitle(text = "AI 规则工程师（OpenAI 兼容接口）")
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                )
        ) {
            BasicComponent(
                title = "AI 接口配置",
                summary = if (aiConfig.isConfigured) {
                    "已配置：${aiConfig.model}（点击展开修改）"
                } else {
                    "未配置 API Key（支持 DeepSeek / OpenAI / 本地 Ollama，点击配置）"
                },
                onClick = { showAiConfigEditor = !showAiConfigEditor }
            )
            AnimatedVisibility(
                visible = showAiConfigEditor,
                enter = expandVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                ) + fadeIn(tween(durationMillis = 200, easing = FastOutSlowInEasing)),
                exit = shrinkVertically(
                    animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing)
                ) + fadeOut(tween(durationMillis = 150, easing = FastOutSlowInEasing))
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TextField(
                        value = baseUrlInput,
                        onValueChange = { baseUrlInput = it },
                        label = "Base URL（如 https://api.deepseek.com/v1）",
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextField(
                        value = modelInput,
                        onValueChange = { modelInput = it },
                        label = "模型名（如 deepseek-chat / gpt-4o-mini）",
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextField(
                        value = apiKeyInput,
                        onValueChange = { apiKeyInput = it },
                        label = "API Key（仅保存在本地）",
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextField(
                        value = habitPromptInput,
                        onValueChange = { habitPromptInput = it },
                        label = "个人习惯补充提示词（可选，如：给房东转账归为居住）",
                        singleLine = false,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            onSaveAiConfig(baseUrlInput, modelInput, apiKeyInput, habitPromptInput)
                            showAiConfigEditor = false
                            aiStatusMsg = "AI 配置与个人习惯提示词已保存在本地"
                            showTip("AI 配置已保存")
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(text = "保存本地 AI 配置", fontSize = 14.sp)
                    }
                }
            }
        }

        // 2. Sandbox & AI Authoring
        SmallTitle(text = "规则沙盒与 AI 生成")
        val matchResult = remember(testBillInput, customRules) {
            ruleEngine.evaluateRawBill("SANDBOX", testBillInput, customRules)
        }
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                )
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                TextField(
                    value = testBillInput,
                    onValueChange = { testBillInput = it },
                    label = "模拟原始账单文本",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = buildString {
                        if (matchResult.matched) {
                            append("推荐分类：${matchResult.ruleName} → 「${matchResult.category}」")
                        } else {
                            append("未命中规则 → 默认「${matchResult.category}」")
                        }
                        matchResult.amountCents?.let { append(" · ¥${formatCents(it)}") }
                        append("（投递后弹出确认窗）")
                    },
                    fontSize = 13.sp,
                    color = if (matchResult.matched) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            scope.launch {
                                val status = withContext(Dispatchers.IO) {
                                    val extras = Bundle().apply {
                                        putString(BillIngestProvider.KEY_SOURCE, "SANDBOX")
                                        putString(BillIngestProvider.KEY_RAW_TEXT, testBillInput)
                                    }
                                    val reply = context.contentResolver.call(
                                        BillIngestProvider.CONTENT_URI,
                                        BillIngestProvider.METHOD_INGEST_BILL,
                                        null,
                                        extras
                                    )
                                    reply?.getString(BillIngestProvider.KEY_STATUS) ?: "ERROR"
                                }
                                lastDispatchResult = "投递结果：$status"
                                onRefreshAll()
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(text = "模拟 Hook 投递", fontSize = 13.sp)
                    }
                    Button(
                        onClick = {
                            testBillInput = "微信支付 巷口杂货铺消费 ${(10..99).random()}.${(10..99).random()} 元"
                        }
                    ) {
                        Text(text = "换未知样本", fontSize = 13.sp)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { if (!aiLoading) triggerAiForSample(testBillInput) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = if (aiLoading) "AI 生成中..." else "AI 为此样本写规则",
                            fontSize = 13.sp
                        )
                    }
                    Button(
                        onClick = {
                            if (aiLoading) return@Button
                            if (!aiConfig.isConfigured) {
                                showAiConfigEditor = true
                                aiStatusMsg = "未配置 AI 接口：请先在上方「AI 接口配置」填写 API Key"
                                showTip("请先在顶部展开「AI 接口配置」填写 API Key")
                                return@Button
                            }
                            scope.launch {
                                aiLoading = true
                                aiStatusMsg = "正在分析你的 ${correctionLogs.size} 条纠偏习惯..."
                                showTip("正在请求 AI 按你的习惯生成规则...")
                                draftRules = emptyList()
                                when (val res = AiRuleGenerator.generateRulesFromHabits(aiConfig, categories, correctionLogs)) {
                                    is AiRuleResult.Success -> {
                                        draftRules = res.rules
                                        aiStatusMsg = "AI 按你的习惯生成了 ${res.rules.size} 条规则"
                                        showTip("AI 已生成 ${res.rules.size} 条习惯规则，请预览确认")
                                    }
                                    is AiRuleResult.Failure -> {
                                        aiStatusMsg = res.message
                                        showTip(res.message)
                                    }
                                }
                                aiLoading = false
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(text = "按习惯生成 (${correctionLogs.size})", fontSize = 13.sp)
                    }
                }

                AnimatedVisibility(
                    visible = lastDispatchResult != null,
                    enter = expandVertically(
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        )
                    ) + fadeIn(tween(180, easing = FastOutSlowInEasing)),
                    exit = shrinkVertically(tween(160, easing = FastOutSlowInEasing)) +
                        fadeOut(tween(140, easing = FastOutSlowInEasing))
                ) {
                    Text(
                        text = lastDispatchResult.orEmpty(),
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                }
                AnimatedVisibility(
                    visible = aiStatusMsg != null,
                    enter = expandVertically(
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        )
                    ) + fadeIn(tween(180, easing = FastOutSlowInEasing)),
                    exit = shrinkVertically(tween(160, easing = FastOutSlowInEasing)) +
                        fadeOut(tween(140, easing = FastOutSlowInEasing))
                ) {
                    Text(
                        text = aiStatusMsg.orEmpty(),
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.primary
                    )
                }
            }
        }

        // 3. AI Draft Rules Preview & Backtest
        AnimatedVisibility(
            visible = draftRules.isNotEmpty(),
            enter = expandVertically(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow
                )
            ) + fadeIn(tween(220, easing = FastOutSlowInEasing)),
            exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) +
                fadeOut(tween(160, easing = FastOutSlowInEasing))
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SmallTitle(text = "AI 生成的规则草稿（回测确认）")
                draftRules.forEach { draft ->
                    val backtest = ruleEngine.evaluateRawBill("BACKTEST", testBillInput, listOf(draft))
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "${draft.name} → ${draft.recordType.label}「${draft.targetCategory}」",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "匹配条件：${if (draft.isRegex) "正则" else "关键词"}「${draft.pattern}」",
                                fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                            Text(
                                text = if (backtest.matched) "沙盒回测：✅ 命中当前样本" else "沙盒回测：当前沙盒样本未命中（可能针对历史纠偏样本）",
                                fontSize = 12.sp,
                                color = if (backtest.matched) Color(0xFF00A86B) else MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        onAddRule(draft)
                                        draftRules = draftRules - draft
                                        aiStatusMsg = "已启用 AI 规则「${draft.name}」"
                                    }
                                ) {
                                    Text(text = "确认启用规则", fontSize = 13.sp)
                                }
                                Button(onClick = { draftRules = draftRules - draft }) {
                                    Text(text = "丢弃", fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Local Custom / AI Rules List
        SmallTitle(text = "我的本地规则库 (${customRules.size})")
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                )
        ) {
            BasicComponent(
                title = "+ 手动新增一条本地规则",
                summary = "无需 AI 也能直接添加关键词自动分类规则",
                onClick = { showManualRuleForm = !showManualRuleForm }
            )
            AnimatedVisibility(
                visible = showManualRuleForm,
                enter = expandVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                ) + fadeIn(tween(durationMillis = 200, easing = FastOutSlowInEasing)),
                exit = shrinkVertically(
                    animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing)
                ) + fadeOut(tween(durationMillis = 150, easing = FastOutSlowInEasing))
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MiuixSegmentedSwitch(
                        options = listOf("支出规则", "收入规则"),
                        selectedIndex = manualTypeIdx,
                        onSelect = { manualTypeIdx = it }
                    )
                    TextField(
                        value = manualName,
                        onValueChange = { manualName = it },
                        label = "规则名称（如 巷口杂货铺）",
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextField(
                        value = manualPattern,
                        onValueChange = { manualPattern = it },
                        label = "匹配关键词（如 巷口杂货铺）",
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextField(
                        value = manualCategory,
                        onValueChange = { manualCategory = it },
                        label = "目标分类名（如 购物 / 餐饮）",
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            if (manualName.isNotBlank() && manualPattern.isNotBlank() && manualCategory.isNotBlank()) {
                                onAddRule(
                                    CustomRuleEntity(
                                        name = manualName.trim(),
                                        pattern = manualPattern.trim(),
                                        isRegex = false,
                                        recordType = if (manualTypeIdx == 0) RecordType.EXPENSE else RecordType.INCOME,
                                        targetCategory = manualCategory.trim(),
                                        createdBy = "USER"
                                    )
                                )
                                manualName = ""
                                manualPattern = ""
                                showManualRuleForm = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(text = "保存到本地规则库", fontSize = 14.sp)
                    }
                }
            }
        }

        customRules.forEach { rule ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = rule.name,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(MiuixTheme.colorScheme.surfaceVariant)
                                    .padding(horizontal = 6.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    text = if (rule.createdBy == "AI") "AI 生成" else "手动",
                                    fontSize = 10.sp,
                                    color = MiuixTheme.colorScheme.primary
                                )
                            }
                        }
                        Text(
                            text = "${if (rule.isRegex) "正则" else "关键词"}「${rule.pattern}」→ ${rule.targetCategory}",
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = if (rule.enabled) "已启用" else "已停用",
                            fontSize = 12.sp,
                            color = if (rule.enabled) Color(0xFF00A86B) else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier
                                .clickable { onToggleRule(rule.id, !rule.enabled) }
                                .padding(4.dp)
                        )
                        Text(
                            text = "删除",
                            fontSize = 12.sp,
                            color = Color(0xFFE53935),
                            modifier = Modifier
                                .clickable { onDeleteRule(rule.id) }
                                .padding(4.dp)
                        )
                    }
                }
            }
        }

        // 5. Recent Raw Captured Events (actions always visible; tap to expand full raw payload)
        SmallTitle(text = "最近捕获的原始事件 (${rawEvents.size}) · 点击可展开完整原始信息")
        if (rawEvents.isEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                BasicComponent(
                    title = "暂无捕获事件",
                    summary = "启用 LSPosed 模块后，微信/支付宝/云闪付交易通知或上方模拟投递都会显示在这里"
                )
            }
        } else {
            val visibleEvents = remember(rawEvents, showAllEvents) {
                if (showAllEvents) rawEvents.take(20) else rawEvents.take(6)
            }
            visibleEvents.forEach { ev ->
                val isExpanded = expandedEventId == ev.id
                // Avoid eager regex evaluation on all raw events during initial page composition;
                // only run live re-evaluation when the user expands a specific event.
                val liveEval = if (isExpanded) {
                    remember(ev.id, ev.rawText, customRules) {
                        ruleEngine.evaluateRawBill(ev.source, ev.rawText, customRules)
                    }
                } else {
                    null
                }
                Card(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                expandedEventId = if (isExpanded) null else ev.id
                            }
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${ev.source} · ${ev.status}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.primary
                            )
                            Text(
                                text = "${formatTimeShort(ev.createdAt)} · " + if (isExpanded) "收起原文 ▲" else "展开原文 ▼",
                                fontSize = 11.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }

                        if (!isExpanded) {
                            Text(
                                text = ev.rawText.take(120).replace("\n", " "),
                                fontSize = 13.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        AnimatedVisibility(
                            visible = isExpanded,
                            enter = expandVertically(
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMediumLow
                                )
                            ) + fadeIn(tween(durationMillis = 180, easing = FastOutSlowInEasing)),
                            exit = shrinkVertically(
                                animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing)
                            ) + fadeOut(tween(durationMillis = 140, easing = FastOutSlowInEasing))
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "原始捕获完整信息（共 ${ev.rawText.length} 字符）：",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MiuixTheme.colorScheme.surfaceVariant)
                                        .padding(10.dp)
                                ) {
                                    Text(
                                        text = ev.rawText,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = MiuixTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }

                        Text(
                            text = if (liveEval != null) {
                                buildString {
                                    append("最新规则试算：")
                                    if (liveEval.matched) {
                                        append("命中 ${liveEval.ruleName} → ${liveEval.recordType.label}「${liveEval.category}」")
                                    } else {
                                        append("未命中规则 → ${liveEval.recordType.label}「${liveEval.category}」")
                                    }
                                    liveEval.amountCents?.let { append(" · ¥${formatCents(it)}") }
                                        ?: append(" · 未提取到金额")
                                }
                            } else {
                                buildString {
                                    append("识别分类：「${ev.matchedCategory.ifEmpty { "未分类" }}」")
                                    ev.amountCents?.let { append(" · ¥${formatCents(it)}") }
                                }
                            },
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )

                        // Always-visible action buttons (2x2 clean grid)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                val isSlmRunning = slmRunningEventId == ev.id
                                Button(
                                    onClick = {
                                        if (slmRunningEventId != null) return@Button
                                        if (!LocalSlmEngine.isSelectedBackendReady(context)) {
                                            showTip("方案 C 请先下载模型，或先切换至方案 B")
                                            return@Button
                                        }
                                        slmRunningEventId = ev.id
                                        showTip("正在用${localAiBackend.label}识别...")
                                        scope.launch {
                                            val slm = withContext(Dispatchers.IO) {
                                                LocalSlmEngine.parseBillWithSelectedBackend(
                                                    context = context,
                                                    source = ev.source,
                                                    rawText = ev.rawText,
                                                    categories = categories,
                                                    customHabitPrompt = aiConfig.customHabitPrompt
                                                )
                                            }
                                            slmRunningEventId = null
                                            if (slm.ok) {
                                                val ruleAmt = ev.amountCents?.takeIf { it > 0L }
                                                    ?: ruleEngine.evaluateRawBill(ev.source, ev.rawText, customRules).amountCents?.takeIf { it > 0L }
                                                val finalAmt = slm.amountCents?.takeIf { it > 0L } ?: ruleAmt ?: 0L
                                                val summaryText = if (slm.note.isNotBlank()) {
                                                    "${slm.note} · [本地AI ${slm.latencyMs}ms] ${ev.rawText}"
                                                } else {
                                                    "[本地AI ${slm.latencyMs}ms] ${ev.rawText}"
                                                }
                                                if (Settings.canDrawOverlays(context)) {
                                                    FloatingConfirmService.show(
                                                        context = context,
                                                        source = ev.source,
                                                        rawText = summaryText,
                                                        amountCents = finalAmt,
                                                        type = slm.recordType,
                                                        suggestedCategory = slm.category
                                                    )
                                                    showTip("本地 AI (${slm.latencyMs}ms)：${slm.recordType.label}「${slm.category}」")
                                                } else {
                                                    showTip("本地 AI (${slm.latencyMs}ms)：${slm.recordType.label}「${slm.category}」¥${formatCents(finalAmt)}（请先授予悬浮窗权限）")
                                                }
                                            } else {
                                                showTip("本地 AI 识别失败：${slm.error}")
                                            }
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        text = if (isSlmRunning) "本地识别中..." else "本地 AI 识别",
                                        fontSize = 12.sp
                                    )
                                }
                                Button(
                                    onClick = {
                                        scope.launch {
                                            val status = withContext(Dispatchers.IO) {
                                                val extras = Bundle().apply {
                                                    putString(BillIngestProvider.KEY_SOURCE, ev.source)
                                                    putString(BillIngestProvider.KEY_RAW_TEXT, ev.rawText)
                                                    putBoolean(BillIngestProvider.KEY_BYPASS_DEDUP, true)
                                                }
                                                val reply = context.contentResolver.call(
                                                    BillIngestProvider.CONTENT_URI,
                                                    BillIngestProvider.METHOD_INGEST_BILL,
                                                    null,
                                                    extras
                                                )
                                                reply?.getString(BillIngestProvider.KEY_STATUS) ?: "ERROR"
                                            }
                                            lastDispatchResult = "重新匹配结果：$status"
                                            showTip("已重新匹配（$status）")
                                            onRefreshAll()
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(text = "重新匹配规则", fontSize = 12.sp)
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        testBillInput = ev.rawText
                                        if (!aiLoading) triggerAiForSample(ev.rawText)
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(text = "云端 AI 写规则", fontSize = 12.sp)
                                }
                                Button(
                                    onClick = {
                                        testBillInput = ev.rawText
                                        lastDispatchResult = "已填入上方沙盒输入框"
                                        showTip("已填入上方沙盒，可上滑查看试算结果")
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(text = "进沙盒", fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
            if (rawEvents.size > 6) {
                Button(
                    onClick = { showAllEvents = !showAllEvents },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (showAllEvents) "收起部分历史事件" else "查看更多历史事件 (共 ${rawEvents.size} 条)",
                        fontSize = 13.sp
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
    }
}
