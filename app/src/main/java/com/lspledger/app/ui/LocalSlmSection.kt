package com.lspledger.app.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lspledger.app.data.LocalAiBackend
import com.lspledger.app.engine.BgeOnnxEncoder
import com.lspledger.app.engine.BgeOnlineClassifier
import com.lspledger.app.engine.DeviceAiProfile
import com.lspledger.app.engine.LocalSlmEngine
import com.lspledger.app.engine.LocalSlmNative
import com.lspledger.app.engine.SlmVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.extra.SuperSwitch
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale

@Composable
fun LocalSlmCard(
    localSlmEnabled: Boolean,
    localAiBackend: LocalAiBackend,
    onToggleLocalSlm: (Boolean) -> Unit,
    onChangeLocalAiBackend: (LocalAiBackend) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Plan A: bge-base-zh-v1.5 ONNX + local self-training head
    var bgeAvailable by remember { mutableStateOf(BgeOnnxEncoder.isModelAvailable(context)) }
    var bgeSizeMb by remember { mutableStateOf(BgeOnnxEncoder.getModelSizeMb(context)) }
    var bgeInMemory by remember { mutableStateOf(BgeOnnxEncoder.isLoadedInMemory()) }
    var bgeDownloading by remember { mutableStateOf(false) }
    var bgeProgress by remember { mutableFloatStateOf(0f) }
    var bgeDownloadText by remember { mutableStateOf("") }
    var bgeTraining by remember { mutableStateOf(false) }
    var bgeTrainText by remember { mutableStateOf("") }
    var bgeTrainedCats by remember { mutableStateOf(0) }
    var bgeTrainedSamples by remember { mutableStateOf(0) }

    // Plan B (Qwen2.5-1.5B) / Plan C (Qwen2.5-3B) GGUF via llama.cpp
    val activeSlmVariant = if (localAiBackend == LocalAiBackend.PLAN_C_QWEN_3B) {
        SlmVariant.QWEN_3B
    } else {
        SlmVariant.QWEN_1_5B
    }
    var slmAvailable by remember(activeSlmVariant) { mutableStateOf(LocalSlmEngine.isModelAvailable(context, activeSlmVariant)) }
    var slmSizeMb by remember(activeSlmVariant) { mutableStateOf(LocalSlmEngine.getModelSizeMb(context, activeSlmVariant)) }
    var slmInMemory by remember(activeSlmVariant) { mutableStateOf(LocalSlmEngine.isModelLoadedInMemory(activeSlmVariant)) }
    var slmDownloading by remember { mutableStateOf(false) }
    var slmProgress by remember { mutableFloatStateOf(0f) }
    var slmDownloadText by remember { mutableStateOf("") }

    fun refreshStatus(variant: SlmVariant = activeSlmVariant) {
        slmAvailable = LocalSlmEngine.isModelAvailable(context, variant)
        slmSizeMb = LocalSlmEngine.getModelSizeMb(context, variant)
        slmInMemory = LocalSlmEngine.isModelLoadedInMemory(variant)
        bgeAvailable = BgeOnnxEncoder.isModelAvailable(context)
        bgeSizeMb = BgeOnnxEncoder.getModelSizeMb(context)
        bgeInMemory = BgeOnnxEncoder.isLoadedInMemory()
        scope.launch {
            val (cats, samples) = withContext(Dispatchers.IO) {
                BgeOnlineClassifier.getTrainedStatsSync(context)
            }
            bgeTrainedCats = cats
            bgeTrainedSamples = samples
        }
    }

    LaunchedEffect(activeSlmVariant) {
        refreshStatus(activeSlmVariant)
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            Toast.makeText(context, "正在导入 GGUF 模型...", Toast.LENGTH_SHORT).show()
            val res = LocalSlmEngine.importModelFromUri(context, uri, activeSlmVariant)
            refreshStatus(activeSlmVariant)
            if (res.isSuccess) {
                Toast.makeText(context, "模型导入成功", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, res.exceptionOrNull()?.message ?: "导入失败", Toast.LENGTH_LONG).show()
            }
        }
    }

    val currentBackendReady = localAiBackend == LocalAiBackend.PLAN_A_BGE || slmAvailable
    val hwProfile = remember { DeviceAiProfile.detect() }

    SmallTitle(text = "第一步 · 选择并启用本地离线 AI")
    Card(modifier = Modifier.fillMaxWidth()) {
        val titleText = when (localAiBackend) {
            LocalAiBackend.PLAN_A_BGE -> "方案 A · BGE 极速语义"
            LocalAiBackend.PLAN_B_QWEN_1_5B -> "方案 B · Qwen2.5-1.5B（均衡推荐）"
            LocalAiBackend.PLAN_C_QWEN_3B -> "方案 C · Qwen2.5-3B（满血准度）"
        }
        val statusSummary = when (localAiBackend) {
            LocalAiBackend.PLAN_A_BGE -> if (bgeAvailable) {
                String.format(
                    Locale.US,
                    "已就绪 (%.1f MB) · 已自学习 %d 分类 / %d 条账单\n硬件加速：%s",
                    bgeSizeMb,
                    bgeTrainedCats,
                    bgeTrainedSamples,
                    hwProfile.summaryBadge
                )
            } else {
                "首次使用请点下方一键下载 (~98 MB)\n硬件加速：${hwProfile.summaryBadge}"
            }
            LocalAiBackend.PLAN_B_QWEN_1_5B, LocalAiBackend.PLAN_C_QWEN_3B -> buildString {
                if (!LocalSlmNative.isLibraryLoaded) {
                    append("原生推理库未加载")
                } else if (slmAvailable) {
                    append(String.format(Locale.US, "已就绪 (%.1f MB)", slmSizeMb))
                    append(if (slmInMemory) " · 内存中（空闲2分钟自动释放）" else " · 1.2s 优雅弹窗 + 后台抢跑识别")
                    append("\n硬件加速：").append(hwProfile.summaryBadge)
                } else {
                    if (localAiBackend == LocalAiBackend.PLAN_C_QWEN_3B) {
                        append("未下载模型（约 1.85 GB，陌生商户精准归类 + 商户备注）")
                    } else {
                        append("未下载模型（约 935 MB，速度与准度均衡 + 商户备注）")
                    }
                    append("\n硬件加速：").append(hwProfile.summaryBadge)
                }
            }
        }

        BasicComponent(title = titleText, summary = statusSummary)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MiuixSegmentedSwitch(
                options = LocalAiBackend.entries.map { it.label },
                selectedIndex = LocalAiBackend.entries.indexOf(localAiBackend).coerceAtLeast(0),
                onSelect = { idx ->
                    val chosen = LocalAiBackend.entries.getOrElse(idx) { LocalAiBackend.PLAN_A_BGE }
                    onChangeLocalAiBackend(chosen)
                    Toast.makeText(
                        context,
                        when (chosen) {
                            LocalAiBackend.PLAN_A_BGE -> "已切换至方案 A（BGE 极速语义 + 自学习）"
                            LocalAiBackend.PLAN_B_QWEN_1_5B -> "已切换至方案 B（Qwen2.5-1.5B 均衡版）"
                            LocalAiBackend.PLAN_C_QWEN_3B -> "已切换至方案 C（Qwen2.5-3B 满血版）"
                        },
                        Toast.LENGTH_SHORT
                    ).show()
                }
            )
        }

        SuperSwitch(
            title = "启用本地 AI 自动识别",
            summary = "微信/支付宝支付后直接由当前模型识别并弹出记账窗口",
            checked = localSlmEnabled && currentBackendReady,
            onCheckedChange = { wantEnable ->
                if (wantEnable && !currentBackendReady) {
                    Toast.makeText(context, "请先下载当前方案的模型文件", Toast.LENGTH_SHORT).show()
                    onToggleLocalSlm(false)
                } else {
                    onToggleLocalSlm(wantEnable)
                    Toast.makeText(
                        context,
                        if (wantEnable) "已启用本地 AI 自动识别" else "已关闭自动识别",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Plan A: bge-base-zh-v1.5 ONNX + local self-training
            if (localAiBackend == LocalAiBackend.PLAN_A_BGE) {
                if (bgeDownloading) {
                    Text(
                        text = bgeDownloadText.ifBlank { "正在从 ModelScope 镜像下载 bge-base-zh-v1.5..." },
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
                                .fillMaxWidth(bgeProgress.coerceIn(0.02f, 1f))
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(MiuixTheme.colorScheme.primary)
                        )
                    }
                    Button(
                        onClick = { BgeOnnxEncoder.cancelDownload() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(text = "取消下载", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else if (!bgeAvailable) {
                    Button(
                        onClick = {
                            bgeDownloading = true
                            bgeProgress = 0f
                            bgeDownloadText = "正在从国内镜像下载 bge-base-zh-v1.5 (~102 MB)..."
                            scope.launch {
                                val res = BgeOnnxEncoder.downloadModel(context) { dl, total ->
                                    val pct = if (total > 0) dl.toFloat() / total.toFloat() else 0f
                                    bgeProgress = pct
                                    bgeDownloadText = String.format(
                                        Locale.US,
                                        "下载中 %.1f%% (%.1f / %.1f MB)",
                                        pct * 100f,
                                        dl / (1024.0 * 1024.0),
                                        total / (1024.0 * 1024.0)
                                    )
                                }
                                bgeDownloading = false
                                refreshStatus()
                                if (res.isSuccess) {
                                    onToggleLocalSlm(true)
                                    Toast.makeText(
                                        context,
                                        "方案 A 下载完成！点「用历史账单本地自训练」即可立刻变聪明",
                                        Toast.LENGTH_LONG
                                    ).show()
                                } else {
                                    Toast.makeText(
                                        context,
                                        "下载失败：${res.exceptionOrNull()?.message}",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(text = "一键下载方案 A 模型 (~102MB)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    Button(
                        onClick = {
                            if (bgeTraining) return@Button
                            bgeTraining = true
                            bgeTrainText = "正在学习你的历史账单..."
                            scope.launch {
                                val count = withContext(Dispatchers.IO) {
                                    BgeOnlineClassifier.trainFromHistorySync(context) { done, total ->
                                        bgeTrainText = "本地自训练中：$done / $total 条账单..."
                                    }
                                }
                                bgeTraining = false
                                bgeTrainText = ""
                                refreshStatus()
                                Toast.makeText(
                                    context,
                                    if (count > 0) "本地自训练完成！已学习 $count 条历史账单" else "暂无带备注的历史账单可学习",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (bgeTraining) bgeTrainText.ifBlank { "本地自训练中..." } else "用历史账单本地自训练",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MiuixTheme.colorScheme.surfaceVariant)
                                .clickable(enabled = !bgeTraining) {
                                    scope.launch {
                                        if (bgeInMemory) {
                                            withContext(Dispatchers.IO) { BgeOnnxEncoder.unloadModel() }
                                            refreshStatus()
                                            Toast.makeText(context, "已释放内存", Toast.LENGTH_SHORT).show()
                                        } else {
                                            Toast.makeText(context, "正在预热加载...", Toast.LENGTH_SHORT).show()
                                            val ok = withContext(Dispatchers.IO) { BgeOnnxEncoder.ensureLoadedSync(context) }
                                            refreshStatus()
                                            Toast.makeText(context, if (ok) "已预热加载" else "加载失败", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (bgeInMemory) "释放内存" else "预热加载",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(LedgerColors.ExpenseRed.copy(alpha = 0.12f))
                                .clickable(enabled = !bgeTraining) {
                                    BgeOnnxEncoder.deleteModel(context)
                                    refreshStatus()
                                    Toast.makeText(context, "已删除方案 A 模型", Toast.LENGTH_SHORT).show()
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "删除模型",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = LedgerColors.ExpenseRed
                            )
                        }
                    }
                }
            }

            // Plan B (Qwen 1.5B Q4_0) & Plan C (Qwen 3B Q4_0)
            if (localAiBackend == LocalAiBackend.PLAN_B_QWEN_1_5B || localAiBackend == LocalAiBackend.PLAN_C_QWEN_3B) {
                val planShortName = if (localAiBackend == LocalAiBackend.PLAN_C_QWEN_3B) "方案 C" else "方案 B"
                if (slmDownloading) {
                    Text(
                        text = slmDownloadText.ifBlank { "正在连接 ModelScope 镜像..." },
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
                                .fillMaxWidth(slmProgress.coerceIn(0.02f, 1f))
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(MiuixTheme.colorScheme.primary)
                        )
                    }
                    Button(
                        onClick = { LocalSlmEngine.cancelDownload() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(text = "取消下载", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else if (!slmAvailable) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                val targetVariant = activeSlmVariant
                                slmDownloading = true
                                slmProgress = 0f
                                slmDownloadText = "正在从国内镜像下载 ${targetVariant.displayName}..."
                                scope.launch {
                                    val res = LocalSlmEngine.downloadModel(context, targetVariant) { dl, total ->
                                        val pct = if (total > 0) dl.toFloat() / total.toFloat() else 0f
                                        slmProgress = pct
                                        slmDownloadText = String.format(
                                            Locale.US,
                                            "下载中 %.1f%% (%.1f / %.1f MB)",
                                            pct * 100f,
                                            dl / (1024.0 * 1024.0),
                                            total / (1024.0 * 1024.0)
                                        )
                                    }
                                    slmDownloading = false
                                    refreshStatus(targetVariant)
                                    if (res.isSuccess) {
                                        onToggleLocalSlm(true)
                                        Toast.makeText(context, "${planShortName}模型下载完成，已自动启用", Toast.LENGTH_SHORT).show()
                                    } else {
                                        Toast.makeText(
                                            context,
                                            "下载失败：${res.exceptionOrNull()?.message}",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                            },
                            modifier = Modifier.weight(1.3f)
                        ) {
                            Text(
                                text = "一键下载$planShortName (${activeSlmVariant.approxSizeLabel})",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        Button(
                            onClick = { importLauncher.launch(arrayOf("*/*")) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(text = "导入 .gguf", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MiuixTheme.colorScheme.surfaceVariant)
                                .clickable {
                                    val targetVariant = activeSlmVariant
                                    scope.launch {
                                        if (slmInMemory) {
                                            withContext(Dispatchers.IO) { LocalSlmEngine.unloadModel() }
                                            refreshStatus(targetVariant)
                                            Toast.makeText(context, "已从内存卸载模型", Toast.LENGTH_SHORT).show()
                                        } else {
                                            Toast.makeText(context, "正在预热加载模型...", Toast.LENGTH_SHORT).show()
                                            val ok = withContext(Dispatchers.IO) {
                                                LocalSlmEngine.ensureLoadedSync(context, targetVariant)
                                            }
                                            refreshStatus(targetVariant)
                                            Toast.makeText(
                                                context,
                                                if (ok) "模型已预热加载" else "加载失败",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (slmInMemory) "释放内存" else "预热加载",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(LedgerColors.ExpenseRed.copy(alpha = 0.12f))
                                .clickable {
                                    LocalSlmEngine.deleteModel(context, activeSlmVariant)
                                    refreshStatus(activeSlmVariant)
                                    Toast.makeText(context, "已删除${planShortName}模型", Toast.LENGTH_SHORT).show()
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "删除模型",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = LedgerColors.ExpenseRed
                            )
                        }
                    }
                }
            }
        }
    }
}
