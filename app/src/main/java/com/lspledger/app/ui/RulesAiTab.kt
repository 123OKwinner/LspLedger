package com.lspledger.app.ui

import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lspledger.app.data.AiConfig
import com.lspledger.app.data.AppLogStore
import com.lspledger.app.data.CategoryEntity
import com.lspledger.app.data.LedgerRepository
import com.lspledger.app.data.LocalAiBackend
import com.lspledger.app.data.RawEventItem
import com.lspledger.app.data.formatCents
import com.lspledger.app.engine.LocalKotlinRuleEngine
import com.lspledger.app.engine.LocalSlmEngine
import com.lspledger.app.overlay.FloatingConfirmService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Clean, beginner-friendly AI Recognition tab:
 * 1. Choose & enable Local AI model (Plan A: BGE Semantic / Plan B: Qwen 0.5B)
 * 2. Optional personal habit notes (collapsed by default)
 * 3. Recent captured payment events with 1-tap Local AI recognition -> bottom confirmation popup
 */
@Composable
fun RulesAiSection(
    ruleEngine: LocalKotlinRuleEngine,
    aiConfig: AiConfig,
    localSlmEnabled: Boolean,
    localAiBackend: LocalAiBackend,
    categories: List<CategoryEntity>,
    rawEvents: List<RawEventItem>,
    onToggleLocalSlm: (Boolean) -> Unit,
    onChangeLocalAiBackend: (LocalAiBackend) -> Unit,
    onSaveHabitPrompt: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var showHabitEditor by remember { mutableStateOf(false) }
    var habitInput by remember(aiConfig.customHabitPrompt) { mutableStateOf(aiConfig.customHabitPrompt) }
    var showAllEvents by remember { mutableStateOf(false) }
    var slmRunningEventId by remember { mutableStateOf<Long?>(null) }
    var exportingEvents by remember { mutableStateOf(false) }

    fun showTip(msg: String) {
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    val exportEventsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        exportingEvents = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val events = LedgerRepository(context).queryAllRawEventsSync(limit = 500)
                    val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                    val arr = JSONArray()
                    events.forEach { ev ->
                        val item = JSONObject().apply {
                            put("id", ev.id)
                            put("time", sdf.format(Date(ev.createdAt)))
                            put("source", ev.source)
                            put("status", ev.status)
                            if (ev.amountCents != null) put("amountYuan", formatCents(ev.amountCents))
                            put("matchedCategory", ev.matchedCategory)
                            put("rawText", AppLogStore.sanitize(ev.rawText, redactAmounts = false))
                        }
                        arr.put(item)
                    }
                    val root = JSONObject().apply {
                        put("exportedAt", sdf.format(Date()))
                        put("count", events.size)
                        put("events", arr)
                    }
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(root.toString(2).toByteArray(Charsets.UTF_8))
                    } ?: throw IllegalStateException("无法写入目标文件")
                    events.size
                }
            }
            exportingEvents = false
            result.onSuccess { count ->
                showTip("已导出 $count 条支付事件（已自动隐藏个人 ID 与手机号）")
            }.onFailure { err ->
                showTip("导出失败：${err.message}")
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 1. Local AI Model Selector & Setup (Plan A / Plan B)
        LocalSlmCard(
            localSlmEnabled = localSlmEnabled,
            localAiBackend = localAiBackend,
            onToggleLocalSlm = onToggleLocalSlm,
            onChangeLocalAiBackend = onChangeLocalAiBackend
        )

        // 2. Optional Personal Habit Prompt (collapsed by default for zero clutter)
        SmallTitle(text = "第二步 · 个人记账习惯（可选）")
        Card(modifier = Modifier.fillMaxWidth()) {
            BasicComponent(
                title = "补充个人消费习惯",
                summary = if (aiConfig.customHabitPrompt.isNotBlank()) {
                    aiConfig.customHabitPrompt.take(40)
                } else {
                    "例如「给房东转账算居住」「便利店算餐饮」（点击展开编辑）"
                },
                onClick = { showHabitEditor = !showHabitEditor }
            )
            if (showHabitEditor) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextField(
                        value = habitInput,
                        onValueChange = { habitInput = it },
                        label = "输入你的个人分类偏好（用于方案 B / 方案 C 提示词）",
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            onSaveHabitPrompt(habitInput)
                            showHabitEditor = false
                            showTip("个人记账习惯已保存")
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(text = "保存习惯", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // 3. Recent Captured Payment Events
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SmallTitle(
                text = "第三步 · 最近捕获的支付事件 (${rawEvents.size})",
                modifier = Modifier.weight(1f)
            )
            if (rawEvents.isNotEmpty()) {
                Text(
                    text = if (exportingEvents) "导出中..." else "导出",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (exportingEvents) {
                        MiuixTheme.colorScheme.onSurfaceVariantSummary
                    } else {
                        MiuixTheme.colorScheme.primary
                    },
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = !exportingEvents) {
                            val ts = SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date())
                            exportEventsLauncher.launch("LspLedger_events_$ts.json")
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
        if (rawEvents.isEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                BasicComponent(
                    title = "等待微信 / 支付宝交易触发",
                    summary = "在微信或支付宝完成支付/转账/收红包后，系统会自动弹出记账窗口，原始记录也会留存在这里"
                )
            }
        } else {
            val visibleEvents = remember(rawEvents, showAllEvents) {
                if (showAllEvents) rawEvents.take(20) else rawEvents.take(6)
            }
            visibleEvents.forEach { ev ->
                key(ev.id) {
                    var isExpanded by remember(ev.id) { mutableStateOf(false) }
                    val previewText = remember(ev.id, ev.rawText) {
                        ev.rawText
                            .replace(Regex("^\\[[^\\]]+\\]\\s*"), "")
                            .replace("\n", " ")
                            .trim()
                            .take(120)
                    }
                    val formattedTime = remember(ev.createdAt) { formatTimeShort(ev.createdAt) }
                    val isSlmRunning = slmRunningEventId == ev.id

                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { isExpanded = !isExpanded }
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = formatEventSource(ev.source),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MiuixTheme.colorScheme.primary
                                )
                                Text(
                                    text = "$formattedTime · " + if (isExpanded) "收起 ▲" else "原文 ▼",
                                    fontSize = 11.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                            }

                            if (!isExpanded) {
                                Text(
                                    text = previewText,
                                    fontSize = 12.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 260.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(MiuixTheme.colorScheme.surfaceVariant)
                                        .verticalScroll(rememberScrollState())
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

                            Button(
                                onClick = {
                                    if (slmRunningEventId != null) return@Button
                                    if (!LocalSlmEngine.isSelectedBackendReady(context)) {
                                        showTip("请先在顶部下载当前方案的模型")
                                        return@Button
                                    }
                                    val fallbackEval = ruleEngine.evaluateRawBill(ev.source, ev.rawText, emptyList())
                                    val instantAmt = ev.amountCents?.takeIf { it > 0L }
                                        ?: fallbackEval.amountCents?.takeIf { it > 0L }
                                        ?: 0L
                                    // For 1.5B / 3B models: 0ms instant popup + async AI highlight
                                    if (localAiBackend != LocalAiBackend.PLAN_A_BGE && Settings.canDrawOverlays(context)) {
                                        val instantType = LocalSlmEngine.detectDefiniteDirection(ev.rawText)
                                            ?: fallbackEval.recordType
                                        val initCat = if (instantType == com.lspledger.app.data.RecordType.EXPENSE) "其他" else "其他收入"
                                        FloatingConfirmService.show(
                                            context = context,
                                            source = ev.source,
                                            rawText = ev.rawText,
                                            amountCents = instantAmt,
                                            type = instantType,
                                            suggestedCategory = initCat,
                                            autoRunLocalAi = true
                                        )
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
                                            val finalAmt = slm.amountCents?.takeIf { it > 0L } ?: instantAmt
                                            val summaryText = slm.note.ifBlank { ev.rawText }
                                            if (Settings.canDrawOverlays(context)) {
                                                FloatingConfirmService.show(
                                                    context = context,
                                                    source = ev.source,
                                                    rawText = summaryText,
                                                    amountCents = finalAmt,
                                                    type = slm.recordType,
                                                    suggestedCategory = slm.category
                                                )
                                                showTip("识别完成：${slm.recordType.label}「${slm.category}」")
                                            } else {
                                                showTip("识别结果：${slm.recordType.label}「${slm.category}」¥${formatCents(finalAmt)}（请先授予悬浮窗权限）")
                                            }
                                        } else {
                                            showTip("识别失败：${slm.error}")
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = if (isSlmRunning) "本地 AI 识别中..." else "本地 AI 识别并记账",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium
                                )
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
                        text = if (showAllEvents) "收起部分记录" else "查看更多捕获记录 (共 ${rawEvents.size} 条)",
                        fontSize = 13.sp
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
    }
}

private fun formatEventSource(source: String): String = when {
    source.startsWith("SMS") -> "银行短信"
    source.startsWith("WECHAT") -> "微信"
    source.startsWith("ALIPAY") -> "支付宝"
    source.startsWith("UNIONPAY") -> "云闪付"
    source == "SANDBOX" -> "模拟"
    else -> source
}
