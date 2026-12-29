package com.lspledger.app.ui

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Security
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lspledger.app.XposedStatus
import com.lspledger.app.data.LocalAiBackend
import com.lspledger.app.engine.BgeOnnxEncoder
import com.lspledger.app.engine.LocalSlmEngine
import com.lspledger.app.engine.SlmVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale

/**
 * Interactive 4-step first-launch setup wizard in native Miuix style.
 * Guides new users through:
 * 1. LSPosed module activation check
 * 2. Overlay permission + 1-tap Root HyperOS background/popup authorization
 * 3. Selecting & downloading a local offline AI model (BGE / Qwen 1.5B / Qwen 3B)
 * 4. Ready to use summary
 */
@Composable
fun OnboardingOverlay(
    visible: Boolean,
    xposedStatus: XposedStatus,
    canOverlay: Boolean,
    localAiBackend: LocalAiBackend,
    autoRecordToastOnly: Boolean,
    onOpenOverlaySettings: () -> Unit,
    onChangeLocalAiBackend: (LocalAiBackend) -> Unit,
    onToggleAutoRecordToastOnly: (Boolean) -> Unit,
    onEnableLocalAi: () -> Unit,
    onFinish: () -> Unit
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + slideInVertically { it / 8 },
        exit = fadeOut() + slideOutVertically { it / 8 }
    ) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var step by remember { mutableIntStateOf(0) }
        var rootGranted by remember { mutableStateOf(false) }
        var isDownloading by remember { mutableStateOf(false) }
        var dlProgress by remember { mutableFloatStateOf(0f) }
        var dlStatus by remember { mutableStateOf("") }
        var modelCheckTick by remember { mutableIntStateOf(0) }

        val bgeReady = remember(modelCheckTick) { BgeOnnxEncoder.isModelAvailable(context) }
        val q15Ready = remember(modelCheckTick) { LocalSlmEngine.isModelAvailable(context, SlmVariant.QWEN_1_5B) }
        val q3Ready = remember(modelCheckTick) { LocalSlmEngine.isModelAvailable(context, SlmVariant.QWEN_3B) }
        val q05Ready = remember(modelCheckTick) { LocalSlmEngine.isModelAvailable(context, SlmVariant.QWEN_0_5B_LEDGER) }

        val selectedReady = when (localAiBackend) {
            LocalAiBackend.PLAN_A_BGE -> bgeReady
            LocalAiBackend.PLAN_B_QWEN_1_5B -> q15Ready
            LocalAiBackend.PLAN_C_QWEN_3B -> q3Ready
            LocalAiBackend.PLAN_D_LEDGER_0_5B -> q05Ready
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MiuixTheme.colorScheme.surface)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top bar: step indicator + skip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (i in 0 until 4) {
                        Box(
                            modifier = Modifier
                                .height(6.dp)
                                .size(width = if (i == step) 22.dp else 6.dp, height = 6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (i <= step) MiuixTheme.colorScheme.primary
                                    else MiuixTheme.colorScheme.surfaceVariant
                                )
                        )
                    }
                }
                Text(
                    text = "跳过引导",
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onFinish() }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }

            // Middle content
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                when (step) {
                    0 -> {
                        StepHeader(
                            icon = Icons.Rounded.Extension,
                            stepLabel = "第 1 步 / 共 4 步",
                            title = "激活 LSPosed 模块",
                            subtitle = "LspLedger 通过 LSPosed 在微信 / 支付宝完成支付时自动捕获账单，平时 0 内存 0 耗电。"
                        )
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                StatusRow(
                                    ok = xposedStatus.active,
                                    okText = "模块已激活 (${xposedStatus.frameworkName} · 作用域 ${xposedStatus.scopeCount} 个应用)",
                                    pendingText = "模块尚未激活，请按下方 3 步开启"
                                )
                                if (!xposedStatus.active) {
                                    Text(
                                        text = "1. 打开 LSPosed 管理器 → 模块 → 开启 LspLedger\n2. 勾选作用域：微信、支付宝、云闪付\n3. 强行停止并重新打开微信/支付宝即可生效",
                                        fontSize = 13.sp,
                                        lineHeight = 20.sp,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                    )
                                }
                            }
                        }
                    }

                    1 -> {
                        StepHeader(
                            icon = Icons.Rounded.Security,
                            stepLabel = "第 2 步 / 共 4 步",
                            title = "授予弹窗与防杀权限",
                            subtitle = "确保在微信/支付宝支付后，记账弹窗能够正常弹出，不被系统拦截。"
                        )
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                StatusRow(
                                    ok = canOverlay,
                                    okText = "悬浮窗权限已授予",
                                    pendingText = "需要悬浮窗权限（用于底部弹出记账窗）"
                                )
                                if (!canOverlay) {
                                    Button(
                                        onClick = onOpenOverlaySettings,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(text = "前往开启悬浮窗权限", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }

                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                StatusRow(
                                    ok = rootGranted,
                                    okText = "Root 后台防杀与 HyperOS 弹窗权限已授予",
                                    pendingText = "一键 Root 授权（省电白名单 + 后台弹出界面）"
                                )
                                Button(
                                    onClick = {
                                        scope.launch(Dispatchers.IO) {
                                            val pkg = context.packageName
                                            val cmd = listOf(
                                                "dumpsys deviceidle whitelist +$pkg",
                                                "appops set $pkg RUN_IN_BACKGROUND allow",
                                                "appops set $pkg RUN_ANY_IN_BACKGROUND allow",
                                                "appops set $pkg SYSTEM_ALERT_WINDOW allow",
                                                "appops set $pkg 10021 allow",
                                                "appops set $pkg 10008 allow"
                                            ).joinToString("; ")
                                            val ok = runCatching {
                                                Runtime.getRuntime().exec(arrayOf("su", "-c", cmd)).waitFor() == 0
                                            }.getOrDefault(false)
                                            withContext(Dispatchers.Main) {
                                                rootGranted = ok
                                                Toast.makeText(
                                                    context,
                                                    if (ok) "Root 防杀与后台弹窗权限已全部授予" else "未获取到 Root 权限，请检查授权",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = if (rootGranted) "已授权（点击可重新执行）" else "一键 Root 授权",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }

                    2 -> {
                        StepHeader(
                            icon = Icons.Rounded.AutoAwesome,
                            stepLabel = "第 3 步 / 共 4 步",
                            title = "选择本地离线 AI 模型",
                            subtitle = "100% 在手机本地离线运行，不上传任何账单隐私；用完 2 分钟自动释放内存。"
                        )

                        val plans = listOf(
                            Triple(
                                LocalAiBackend.PLAN_A_BGE,
                                "方案 A · 轻量语义 (~98MB)",
                                if (bgeReady) "已就绪 ✓ · 响应快，体积小，支持按历史账单学习" else "体积小，响应快，支持按历史账单持续学习"
                            ),
                            Triple(
                                LocalAiBackend.PLAN_B_QWEN_1_5B,
                                "方案 B · Qwen2.5-1.5B（推荐 · ~935MB）",
                                if (q15Ready) "已就绪 ✓ · 速度与准确度均衡，自动提取商户备注" else "速度与准确度均衡，可自动识别分类与商户备注"
                            ),
                            Triple(
                                LocalAiBackend.PLAN_C_QWEN_3B,
                                "方案 C · Qwen2.5-3B（高精度 · ~1.85GB）",
                                if (q3Ready) "已就绪 ✓ · 识别准确度最高" else "识别准确度最高，适合存储空间充裕的设备"
                            )
                        )

                        plans.forEach { (backend, title, desc) ->
                            val selected = localAiBackend == backend
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(
                                            if (selected) MiuixTheme.colorScheme.primary.copy(alpha = 0.08f)
                                            else Color.Transparent
                                        )
                                        .clickable(enabled = !isDownloading) {
                                            onChangeLocalAiBackend(backend)
                                        }
                                        .padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = title,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = desc,
                                            fontSize = 12.sp,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                        )
                                    }
                                    if (selected) {
                                        Icon(
                                            imageVector = Icons.Rounded.CheckCircle,
                                            contentDescription = "已选",
                                            tint = MiuixTheme.colorScheme.primary,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                }
                            }
                        }

                        if (isDownloading) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = dlStatus.ifBlank { "正在从 ModelScope 国内镜像高速下载..." },
                                    fontSize = 12.sp,
                                    color = MiuixTheme.colorScheme.primary
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(MiuixTheme.colorScheme.surfaceVariant)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(dlProgress.coerceIn(0.02f, 1f))
                                            .height(6.dp)
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(MiuixTheme.colorScheme.primary)
                                    )
                                }
                            }
                        } else if (!selectedReady) {
                            Button(
                                onClick = {
                                    isDownloading = true
                                    dlProgress = 0f
                                    dlStatus = "正在连接 ModelScope 国内镜像..."
                                    scope.launch {
                                        val res = when (localAiBackend) {
                                            LocalAiBackend.PLAN_A_BGE -> BgeOnnxEncoder.downloadModel(context) { d, t ->
                                                dlProgress = if (t > 0) d.toFloat() / t else 0f
                                                dlStatus = String.format(Locale.US, "下载中 %.1f%% (%.1f / %.1f MB)", dlProgress * 100f, d / 1048576.0, t / 1048576.0)
                                            }
                                            LocalAiBackend.PLAN_B_QWEN_1_5B -> LocalSlmEngine.downloadModel(context, SlmVariant.QWEN_1_5B) { d, t ->
                                                dlProgress = if (t > 0) d.toFloat() / t else 0f
                                                dlStatus = String.format(Locale.US, "下载中 %.1f%% (%.1f / %.1f MB)", dlProgress * 100f, d / 1048576.0, t / 1048576.0)
                                            }
                                            LocalAiBackend.PLAN_C_QWEN_3B -> LocalSlmEngine.downloadModel(context, SlmVariant.QWEN_3B) { d, t ->
                                                dlProgress = if (t > 0) d.toFloat() / t else 0f
                                                dlStatus = String.format(Locale.US, "下载中 %.1f%% (%.1f / %.1f MB)", dlProgress * 100f, d / 1048576.0, t / 1048576.0)
                                            }
                                            LocalAiBackend.PLAN_D_LEDGER_0_5B -> LocalSlmEngine.downloadModel(context, SlmVariant.QWEN_0_5B_LEDGER) { d, t ->
                                                dlProgress = if (t > 0) d.toFloat() / t else 0f
                                                dlStatus = String.format(Locale.US, "下载中 %.1f%% (%.1f / %.1f MB)", dlProgress * 100f, d / 1048576.0, t / 1048576.0)
                                            }
                                        }
                                        isDownloading = false
                                        modelCheckTick++
                                        if (res.isSuccess) {
                                            onEnableLocalAi()
                                            Toast.makeText(context, "模型下载完成并已自动启用", Toast.LENGTH_SHORT).show()
                                        } else {
                                            Toast.makeText(context, "下载失败：${res.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(text = "一键下载当前所选模型", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    else -> {
                        StepHeader(
                            icon = Icons.Rounded.CheckCircle,
                            stepLabel = "第 4 步 / 共 4 步",
                            title = "选择入账方式，准备就绪",
                            subtitle = "你可以随时在「设置」里切换手动确认或全自动 Toast 记账。"
                        )
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text(
                                    text = "AI 识别后的入账方式",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                MiuixSegmentedSwitch(
                                    options = listOf("手动弹窗确认", "全自动记账 (Toast)"),
                                    selectedIndex = if (autoRecordToastOnly) 1 else 0,
                                    accentColor = LedgerColors.IncomeGreen,
                                    onSelect = { idx -> onToggleAutoRecordToastOnly(idx == 1) }
                                )
                                Text(
                                    text = if (autoRecordToastOnly) {
                                        "• 付款/收款后由本地 AI 自动分类并直接入账\n• 仅通过简短提示显示「支出/收入 · 分类 · ¥金额」"
                                    } else {
                                        "• 付款/收款完成后弹出底部记账窗口\n• 自动填入金额、收支、分类与商户备注，确认后入账"
                                    },
                                    fontSize = 13.sp,
                                    lineHeight = 21.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                            }
                        }
                    }
                }
            }

            // Bottom navigation buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (step > 0) {
                    Box(
                        modifier = Modifier
                            .weight(0.6f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MiuixTheme.colorScheme.surfaceVariant)
                            .clickable(enabled = !isDownloading) { step-- }
                            .padding(vertical = 14.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(text = "上一步", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    }
                }
                Button(
                    onClick = {
                        if (isDownloading) return@Button
                        if (step < 3) {
                            step++
                        } else {
                            if (selectedReady) onEnableLocalAi()
                            onFinish()
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = if (step < 3) "下一步" else "开始使用 LspLedger",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun StepHeader(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    stepLabel: String,
    title: String,
    subtitle: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = MiuixTheme.colorScheme.primary,
                modifier = Modifier.size(26.dp)
            )
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = stepLabel,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.primary
        )
        Text(
            text = title,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = subtitle,
            fontSize = 13.sp,
            lineHeight = 20.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
        )
    }
}

@Composable
private fun StatusRow(
    ok: Boolean,
    okText: String,
    pendingText: String
) {
    val color = if (ok) LedgerColors.IncomeGreen else LedgerColors.WarningAmber
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = if (ok) okText else pendingText,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = color
        )
    }
}
