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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lspledger.app.data.CategoryEntity
import com.lspledger.app.data.formatCents
import com.lspledger.app.engine.LocalSlmEngine
import com.lspledger.app.engine.LocalSlmNative
import com.lspledger.app.engine.LocalSlmResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.extra.SuperSwitch
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale

@Composable
fun LocalSlmCard(
    localSlmEnabled: Boolean,
    categories: List<CategoryEntity>,
    customHabitPrompt: String,
    onToggleLocalSlm: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var modelAvailable by remember { mutableStateOf(LocalSlmEngine.isModelAvailable(context)) }
    var modelSizeMb by remember { mutableStateOf(LocalSlmEngine.getModelSizeMb(context)) }
    var inMemory by remember { mutableStateOf(LocalSlmEngine.isModelLoadedInMemory()) }

    var downloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var downloadText by remember { mutableStateOf("") }

    var testing by remember { mutableStateOf(false) }
    var testInput by remember { mutableStateOf("微信支付凭证 | 瑞幸咖啡(软件园店) 付款金额 ¥14.90") }
    var lastTestResult by remember { mutableStateOf<LocalSlmResult?>(null) }

    fun refreshStatus() {
        modelAvailable = LocalSlmEngine.isModelAvailable(context)
        modelSizeMb = LocalSlmEngine.getModelSizeMb(context)
        inMemory = LocalSlmEngine.isModelLoadedInMemory()
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            Toast.makeText(context, "正在导入 GGUF 模型...", Toast.LENGTH_SHORT).show()
            val res = LocalSlmEngine.importModelFromUri(context, uri)
            refreshStatus()
            if (res.isSuccess) {
                Toast.makeText(context, "模型导入成功", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, res.exceptionOrNull()?.message ?: "导入失败", Toast.LENGTH_LONG).show()
            }
        }
    }

    SmallTitle(text = "本地离线小模型（方案 C · Qwen2.5-0.5B）")
    Card(modifier = Modifier.fillMaxWidth()) {
        val statusSummary = buildString {
            if (!LocalSlmNative.isLibraryLoaded) {
                append("原生推理库未加载")
            } else if (modelAvailable) {
                append(String.format(Locale.US, "模型已就绪 (%.1f MB)", modelSizeMb))
                append(if (inMemory) " · 已常驻内存" else " · 首次识别自动加载")
            } else {
                append("未下载模型（约 400 MB，下载后全程离线运行）")
            }
        }

        BasicComponent(
            title = LocalSlmEngine.MODEL_DISPLAY_NAME,
            summary = statusSummary
        )

        SuperSwitch(
            title = "启用本地 AI 自动识别 Hook 账单",
            summary = "Hook 捕获后优先交由本地 Qwen2.5-0.5B 解析收支、金额与分类",
            checked = localSlmEnabled && modelAvailable,
            onCheckedChange = { wantEnable ->
                if (wantEnable && !modelAvailable) {
                    Toast.makeText(context, "请先下载或导入 GGUF 模型文件", Toast.LENGTH_SHORT).show()
                    onToggleLocalSlm(false)
                } else {
                    onToggleLocalSlm(wantEnable)
                    Toast.makeText(
                        context,
                        if (wantEnable) "已启用本地 AI 识别" else "已切回本地规则引擎",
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
            if (downloading) {
                Text(
                    text = downloadText.ifBlank { "正在连接 ModelScope 镜像..." },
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
                            .fillMaxWidth(downloadProgress.coerceIn(0.02f, 1f))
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
            } else if (!modelAvailable) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            downloading = true
                            downloadProgress = 0f
                            downloadText = "正在从国内镜像下载 Qwen2.5-0.5B..."
                            scope.launch {
                                val res = LocalSlmEngine.downloadModel(context) { dl, total ->
                                    val pct = if (total > 0) dl.toFloat() / total.toFloat() else 0f
                                    downloadProgress = pct
                                    downloadText = String.format(
                                        Locale.US,
                                        "下载中 %.1f%% (%.1f / %.1f MB)",
                                        pct * 100f,
                                        dl / (1024.0 * 1024.0),
                                        total / (1024.0 * 1024.0)
                                    )
                                }
                                downloading = false
                                refreshStatus()
                                if (res.isSuccess) {
                                    onToggleLocalSlm(true)
                                    Toast.makeText(context, "本地模型下载完成，已自动启用", Toast.LENGTH_SHORT).show()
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
                        Text(text = "一键下载模型", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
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
                            .clip(RoundedCornerShape(10.dp))
                            .background(MiuixTheme.colorScheme.surfaceVariant)
                            .clickable(enabled = !testing) {
                                scope.launch {
                                    if (inMemory) {
                                        withContext(Dispatchers.IO) { LocalSlmEngine.unloadModel() }
                                        refreshStatus()
                                        Toast.makeText(context, "已从内存卸载模型", Toast.LENGTH_SHORT).show()
                                    } else {
                                        Toast.makeText(context, "正在预热加载模型...", Toast.LENGTH_SHORT).show()
                                        val ok = withContext(Dispatchers.IO) {
                                            LocalSlmEngine.ensureLoadedSync(context)
                                        }
                                        refreshStatus()
                                        Toast.makeText(
                                            context,
                                            if (ok) "模型已预热常驻内存" else "加载失败",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            }
                            .padding(vertical = 10.dp),
                        contentAlignment = androidx.compose.ui.Alignment.Center
                    ) {
                        Text(
                            text = if (inMemory) "释放内存" else "预热加载",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(LedgerColors.ExpenseRed.copy(alpha = 0.12f))
                            .clickable(enabled = !testing) {
                                LocalSlmEngine.deleteModel(context)
                                onToggleLocalSlm(false)
                                lastTestResult = null
                                refreshStatus()
                                Toast.makeText(context, "已删除本地模型文件", Toast.LENGTH_SHORT).show()
                            }
                            .padding(vertical = 10.dp),
                        contentAlignment = androidx.compose.ui.Alignment.Center
                    ) {
                        Text(
                            text = "删除模型",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = LedgerColors.ExpenseRed
                        )
                    }
                }

                // Live local inference tester
                TextField(
                    value = testInput,
                    onValueChange = { testInput = it },
                    label = "输入任意支付/转账原文测试本地 AI",
                    modifier = Modifier.fillMaxWidth()
                )

                Button(
                    onClick = {
                        if (testing) return@Button
                        testing = true
                        Toast.makeText(context, "本地模型推理中...", Toast.LENGTH_SHORT).show()
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                LocalSlmEngine.parseBillSync(
                                    context = context,
                                    source = "SANDBOX",
                                    rawText = testInput,
                                    categories = categories,
                                    customHabitPrompt = customHabitPrompt
                                )
                            }
                            lastTestResult = res
                            testing = false
                            refreshStatus()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (testing) "本地模型推理中..." else "本地 AI 实测识别",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                lastTestResult?.let { res ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MiuixTheme.colorScheme.surfaceVariant)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (res.ok) {
                            val amtText = res.amountCents?.let { "¥${formatCents(it)}" } ?: "未识别金额"
                            Text(
                                text = "耗时 ${res.latencyMs}ms · ${if (res.isBill) "有效账单" else "非账单"} · ${res.recordType.label} · $amtText · 分类「${res.category}」",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (res.isBill) LedgerColors.IncomeGreen else MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                            if (res.note.isNotBlank()) {
                                Text(
                                    text = "提取摘要：${res.note}",
                                    fontSize = 12.sp
                                )
                            }
                        } else {
                            Text(
                                text = "识别失败 (${res.latencyMs}ms)：${res.error}",
                                fontSize = 12.sp,
                                color = LedgerColors.ExpenseRed
                            )
                        }
                        if (res.rawOutput.isNotBlank()) {
                            Text(
                                text = res.rawOutput,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    }
                }
            }
        }
    }
}
