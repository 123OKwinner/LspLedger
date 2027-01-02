package com.lspledger.app.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lspledger.app.data.AppPreferences
import com.lspledger.app.data.UpdateCheckResult
import com.lspledger.app.engine.LocalSlmEngine
import com.lspledger.app.engine.SlmVariant
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale

@Composable
fun UpdateDialogOverlay(
    result: UpdateCheckResult?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var downloadingModel by remember { mutableStateOf(false) }
    var modelProgress by remember { mutableFloatStateOf(0f) }
    var modelStatusText by remember { mutableStateOf("") }

    AnimatedVisibility(
        visible = result != null,
        enter = fadeIn(tween(180, easing = FastOutSlowInEasing)),
        exit = fadeOut(tween(160, easing = FastOutSlowInEasing))
    ) {
        val info = result ?: return@AnimatedVisibility
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { if (!downloadingModel) onDismiss() }
                ),
            contentAlignment = Alignment.BottomCenter
        ) {
            OpaqueBottomSheetSurface(
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .animateEnterExit(
                        enter = slideInVertically(
                            initialOffsetY = { it },
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow
                            )
                        ),
                        exit = slideOutVertically(
                            targetOffsetY = { it },
                            animationSpec = tween(200, easing = FastOutSlowInEasing)
                        )
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        GlassSheetHandle()
                    }

                    Text(
                        text = if (info.hasAnyUpdate) "发现新版本" else "版本检查",
                        fontSize = 19.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurface
                    )

                    // App version status
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = if (info.hasAppUpdate) {
                                "APP 更新：v${info.currentVersion} → ${info.latestTag}" +
                                    if (info.apkSizeMb > 0) String.format(Locale.US, " (%.1f MB)", info.apkSizeMb) else ""
                            } else {
                                "APP 版本：当前 v${info.currentVersion}（已是最新 ${info.latestTag}）"
                            },
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (info.hasAppUpdate) LedgerColors.IncomeGreen else MiuixTheme.colorScheme.onSurface
                        )
                        Text(
                            text = when {
                                info.hasModel05bUpdate -> String.format(
                                    Locale.US,
                                    "0.5B 记账特化模型：发现新版 (%.1f MB)",
                                    info.model05bSizeMb
                                )
                                info.localModel05bInstalled -> "0.5B 记账特化模型：本地已是最新"
                                info.model05bDownloadUrl.isNotEmpty() -> String.format(
                                    Locale.US,
                                    "0.5B 记账特化模型：未安装（可下载 %.1f MB）",
                                    info.model05bSizeMb
                                )
                                else -> "0.5B 记账特化模型：暂无可下载版本"
                            },
                            fontSize = 13.sp,
                            color = if (info.hasModel05bUpdate) {
                                LedgerColors.IncomeGreen
                            } else {
                                MiuixTheme.colorScheme.onSurfaceVariantSummary
                            }
                        )
                    }

                    // Release notes preview
                    if (info.releaseNotes.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 180.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                .verticalScroll(rememberScrollState())
                                .padding(12.dp)
                        ) {
                            Text(
                                text = info.releaseNotes,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = MiuixTheme.colorScheme.onSurface
                            )
                        }
                    }

                    if (downloadingModel) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = modelStatusText.ifBlank { "正在下载 0.5B 特化模型..." },
                                fontSize = 12.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(MiuixTheme.colorScheme.surfaceVariant)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(modelProgress.coerceIn(0f, 1f))
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(LedgerColors.IncomeGreen)
                                )
                            }
                        }
                    }

                    // Action buttons
                    if (info.hasAppUpdate) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    val url = info.apkMirrorUrl.ifBlank { info.apkDownloadUrl.ifBlank { info.releasePageUrl } }
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                    }.onFailure {
                                        Toast.makeText(context, "无法打开浏览器", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = "加速下载 APK",
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Button(
                                onClick = {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.releasePageUrl)))
                                    }.onFailure {
                                        Toast.makeText(context, "无法打开浏览器", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = "前往 Release",
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    if (info.model05bDownloadUrl.isNotEmpty() && (info.hasModel05bUpdate || !info.localModel05bInstalled)) {
                        Button(
                            onClick = {
                                if (downloadingModel) return@Button
                                downloadingModel = true
                                modelProgress = 0f
                                modelStatusText = "正在连接下载服务器..."
                                scope.launch {
                                    val res = LocalSlmEngine.downloadModel(
                                        context = context,
                                        variant = SlmVariant.QWEN_0_5B_LEDGER
                                    ) { downloaded, total ->
                                        if (total > 0L) {
                                            modelProgress = downloaded.toFloat() / total.toFloat()
                                            modelStatusText = String.format(
                                                Locale.US,
                                                "正在下载 0.5B 特化模型：%.1f / %.1f MB (%.0f%%)",
                                                downloaded / (1024f * 1024f),
                                                total / (1024f * 1024f),
                                                modelProgress * 100f
                                            )
                                        }
                                    }
                                    downloadingModel = false
                                    if (res.isSuccess) {
                                        AppPreferences(context).setInstalledModel05bUpdatedAt(info.model05bUpdatedAt)
                                        Toast.makeText(context, "0.5B 记账特化模型已更新完成", Toast.LENGTH_LONG).show()
                                        onDismiss()
                                    } else {
                                        Toast.makeText(
                                            context,
                                            "模型更新失败：${res.exceptionOrNull()?.message}",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = if (downloadingModel) "正在下载特化模型..." else if (info.hasModel05bUpdate) "一键更新 0.5B 特化模型" else "下载 0.5B 特化模型",
                                fontSize = 13.sp,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Button(
                        onClick = { if (!downloadingModel) onDismiss() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (info.hasAnyUpdate) "稍后再说" else "知道了",
                            fontSize = 13.sp,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                }
            }
        }
    }
}
