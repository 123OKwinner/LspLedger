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
import com.lspledger.app.engine.LocalSlmEngine
import com.lspledger.app.engine.LocalSlmNative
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
    slmPriorityFirst: Boolean,
    localAiBackend: LocalAiBackend,
    onToggleLocalSlm: (Boolean) -> Unit,
    onToggleSlmPriority: (Boolean) -> Unit,
    onChangeLocalAiBackend: (LocalAiBackend) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var modelAvailable by remember { mutableStateOf(LocalSlmEngine.isModelAvailable(context)) }
    var modelSizeMb by remember { mutableStateOf(LocalSlmEngine.getModelSizeMb(context)) }
    var inMemory by remember { mutableStateOf(LocalSlmEngine.isModelLoadedInMemory()) }

    var downloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var downloadText by remember { mutableStateOf("") }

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

    val currentBackendReady = localAiBackend == LocalAiBackend.PLAN_B_SEMANTIC || modelAvailable

    SmallTitle(text = "本地离线 AI 模型（方案 B / 方案 C 可共存切换）")
    Card(modifier = Modifier.fillMaxWidth()) {
        val statusSummary = when (localAiBackend) {
            LocalAiBackend.PLAN_B_SEMANTIC ->
                "方案 B 已就绪（<5ms 零内存，内置中文语义原型 + 自动学习你的历史账单）"
            LocalAiBackend.PLAN_C_SLM -> buildString {
                if (!LocalSlmNative.isLibraryLoaded) {
                    append("原生推理库未加载")
                } else if (modelAvailable) {
                    append(String.format(Locale.US, "方案 C 模型已就绪 (%.1f MB)", modelSizeMb))
                    append(if (inMemory) " · 内存中（空闲2分钟自动释放）" else " · 按需加载")
                } else {
                    append("方案 C 未下载模型（约 400 MB，可先切方案 B 零等待使用）")
                }
            }
        }

        BasicComponent(
            title = if (localAiBackend == LocalAiBackend.PLAN_B_SEMANTIC) {
                "方案 B · 轻量语义分类模型"
            } else {
                "方案 C · ${LocalSlmEngine.MODEL_DISPLAY_NAME}"
            },
            summary = statusSummary
        )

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
                    val chosen = LocalAiBackend.entries.getOrElse(idx) { LocalAiBackend.PLAN_B_SEMANTIC }
                    onChangeLocalAiBackend(chosen)
                    Toast.makeText(
                        context,
                        if (chosen == LocalAiBackend.PLAN_B_SEMANTIC) {
                            "已切换至方案 B（轻量语义模型，<5ms 零内存）"
                        } else {
                            "已切换至方案 C（Qwen2.5-0.5B 本地大模型）"
                        },
                        Toast.LENGTH_SHORT
                    ).show()
                }
            )
        }

        SuperSwitch(
            title = "启用本地 AI 识别 Hook 账单",
            summary = "规则未命中时自动交由当前所选本地 AI 识别并弹记账窗",
            checked = localSlmEnabled && currentBackendReady,
            onCheckedChange = { wantEnable ->
                if (wantEnable && !currentBackendReady) {
                    Toast.makeText(context, "方案 C 请先下载模型，或先切换至方案 B", Toast.LENGTH_SHORT).show()
                    onToggleLocalSlm(false)
                } else {
                    onToggleLocalSlm(wantEnable)
                    Toast.makeText(
                        context,
                        if (wantEnable) "已启用本地 AI 识别" else "已切回纯规则引擎",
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
            if (currentBackendReady && localSlmEnabled) {
                MiuixSegmentedSwitch(
                    options = listOf("自定义规则优先", "本地 AI 优先"),
                    selectedIndex = if (slmPriorityFirst) 1 else 0,
                    onSelect = { idx ->
                        val slmFirst = idx == 1
                        onToggleSlmPriority(slmFirst)
                        Toast.makeText(
                            context,
                            if (slmFirst) "已切换：全部账单优先交由本地 AI 识别" else "已切换：自定义规则优先，未命中再走本地 AI",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                )
            }

            // Plan C GGUF model download / memory management controls (always accessible when Plan C is selected)
            if (localAiBackend == LocalAiBackend.PLAN_C_SLM) {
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
                                .clip(RoundedCornerShape(12.dp))
                                .background(MiuixTheme.colorScheme.surfaceVariant)
                                .clickable {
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
                                text = if (inMemory) "释放内存" else "预热加载",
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
                                    LocalSlmEngine.deleteModel(context)
                                    refreshStatus()
                                    Toast.makeText(context, "已删除方案 C 模型文件", Toast.LENGTH_SHORT).show()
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
