package com.lspledger.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lspledger.app.data.CategoryEntity
import com.lspledger.app.data.CustomRuleEntity
import com.lspledger.app.data.LedgerRepository
import com.lspledger.app.data.TransactionItem
import com.lspledger.app.data.WebDavConfig
import com.lspledger.app.data.WebDavSyncInterval
import com.lspledger.app.sync.BackupCrypto
import com.lspledger.app.sync.BillTransferManager
import com.lspledger.app.sync.SyncResult
import com.lspledger.app.sync.WebDavSyncClient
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DataSyncSection(
    repository: LedgerRepository,
    categories: List<CategoryEntity>,
    transactions: List<TransactionItem>,
    customRules: List<CustomRuleEntity>,
    webDavConfig: WebDavConfig,
    webDavSyncInterval: WebDavSyncInterval,
    lastWebDavSyncAt: Long,
    onSaveWebDavConfig: (url: String, user: String, pass: String, encPass: String) -> Unit,
    onChangeSyncInterval: (WebDavSyncInterval) -> Unit,
    onWebDavSynced: (Long) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var statusMsg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    var showWebDavEditor by remember { mutableStateOf(false) }
    var showLocalBackupActions by remember { mutableStateOf(false) }
    var urlInput by remember(webDavConfig) { mutableStateOf(webDavConfig.url) }
    var userInput by remember(webDavConfig) { mutableStateOf(webDavConfig.username) }
    var passInput by remember(webDavConfig) { mutableStateOf(webDavConfig.password) }
    var encPassInput by remember(webDavConfig) { mutableStateOf(webDavConfig.encryptPassword) }

    val dateTag = remember { SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date()) }

    val exportCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            statusMsg = try {
                val bytes = withContext(Dispatchers.IO) {
                    BillTransferManager.exportToCsv(transactions)
                }
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                }
                "CSV 导出成功，共 ${transactions.size} 条账单"
            } catch (t: Throwable) {
                "CSV 导出失败：${t.message}"
            }
            busy = false
        }
    }

    val importCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            statusMsg = try {
                val summary = withContext(Dispatchers.IO) {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("无法读取所选文件")
                    BillTransferManager.importFromCsvBytes(bytes, repository)
                }
                repository.refreshAll()
                "已识别【${summary.detectedFormat}】：导入 ${summary.importedCount} 条，跳过/去重 ${summary.skippedCount} 条"
            } catch (t: Throwable) {
                "CSV 导入失败：${t.message}"
            }
            busy = false
        }
    }

    val exportEncLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val pwd = encPassInput.trim()
        if (pwd.isEmpty()) {
            statusMsg = "请先在下方设置「备份加密密码」"
            showWebDavEditor = true
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            busy = true
            statusMsg = try {
                val encBytes = withContext(Dispatchers.IO) {
                    val json = BillTransferManager.exportFullSnapshotJson(categories, transactions, customRules)
                    BackupCrypto.encrypt(json, pwd)
                }
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(encBytes) }
                }
                "本地 AES-256 加密备份成功 (${encBytes.size} 字节)"
            } catch (t: Throwable) {
                "加密备份失败：${t.message}"
            }
            busy = false
        }
    }

    val importEncLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val pwd = encPassInput.trim()
        if (pwd.isEmpty()) {
            statusMsg = "请先在下方填写「备份加密密码」再恢复"
            showWebDavEditor = true
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            busy = true
            statusMsg = try {
                val summary = withContext(Dispatchers.IO) {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("无法读取备份文件")
                    val plainJson = BackupCrypto.decrypt(bytes, pwd)
                    BillTransferManager.restoreSnapshotJson(plainJson, repository)
                }
                "加密备份恢复完成：合并导入 ${summary.importedCount} 条账单，跳过重复 ${summary.skippedCount} 条"
            } catch (t: Throwable) {
                "解密恢复失败（请检查密码是否正确）：${t.message}"
            }
            busy = false
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SmallTitle(text = "三 · 账单导入导出")
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            if (!busy) importCsvLauncher.launch(arrayOf("*/*"))
                        },
                        modifier = Modifier.weight(1.2f)
                    ) {
                        Text(text = "导入账单 (Excel/CSV)", fontSize = 13.sp)
                    }
                    Button(
                        onClick = {
                            if (!busy) exportCsvLauncher.launch("LspLedger_$dateTag.csv")
                        },
                        modifier = Modifier.weight(0.8f)
                    ) {
                        Text(text = "导出 CSV", fontSize = 13.sp)
                    }
                }
                Text(
                    text = "支持一木记账 (.xls/.xlsx)、微信/支付宝官方账单与钱迹 CSV，自动去重并补齐分类",
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
            }
        }

        SmallTitle(text = "四 · 云同步与加密备份")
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
            val lastSyncHint = if (lastWebDavSyncAt > 0L) {
                " · 上次同步 ${formatTimeShort(lastWebDavSyncAt)}"
            } else {
                ""
            }
            BasicComponent(
                title = "WebDAV 与备份加密密码配置",
                summary = if (webDavConfig.isConfigured) {
                    "已配置 WebDAV$lastSyncHint · 点击展开编辑"
                } else {
                    "点击展开配置坚果云 / 自建 WebDAV 与 AES-256 加密密码"
                },
                onClick = { showWebDavEditor = !showWebDavEditor }
            )

            AnimatedVisibility(
                visible = showWebDavEditor,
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
                    TextField(
                        value = encPassInput,
                        onValueChange = { encPassInput = it },
                        label = "本地/云端 AES-256 备份加密密码（必填）",
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        label = "WebDAV 目录地址（如坚果云）",
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextField(
                        value = userInput,
                        onValueChange = { userInput = it },
                        label = "WebDAV 账号",
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextField(
                        value = passInput,
                        onValueChange = { passInput = it },
                        label = "WebDAV 应用密码",
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            onSaveWebDavConfig(urlInput, userInput, passInput, encPassInput)
                            showWebDavEditor = false
                            statusMsg = "WebDAV 与加密密码配置已保存在本地"
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(text = "保存配置", fontSize = 14.sp)
                    }
                }
            }

            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "自动云同步频率",
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
                MiuixSegmentedSwitch(
                    options = WebDavSyncInterval.entries.map { it.label },
                    selectedIndex = WebDavSyncInterval.entries.indexOf(webDavSyncInterval).coerceAtLeast(0),
                    onSelect = { idx ->
                        val chosen = WebDavSyncInterval.entries.getOrElse(idx) { WebDavSyncInterval.MANUAL }
                        onChangeSyncInterval(chosen)
                        statusMsg = when (chosen) {
                            WebDavSyncInterval.MANUAL -> "已切换为仅手动同步"
                            WebDavSyncInterval.ON_CHANGE -> "已开启：每次记账后后台静默同步（5 秒防抖，不卡顿）"
                            WebDavSyncInterval.DAILY -> "已开启：每 24 小时自动后台同步一次"
                            WebDavSyncInterval.WEEKLY -> "已开启：每 7 天自动后台同步一次"
                        }
                    }
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            if (busy) return@Button
                            val pwd = encPassInput.trim()
                            if (pwd.isEmpty()) {
                                statusMsg = "请先设置备份加密密码再上传 WebDAV"
                                showWebDavEditor = true
                                return@Button
                            }
                            scope.launch {
                                busy = true
                                statusMsg = "正在加密并上传到 WebDAV..."
                                val res = try {
                                    val encBytes = withContext(Dispatchers.IO) {
                                        val json = BillTransferManager.exportFullSnapshotJson(categories, transactions, customRules)
                                        BackupCrypto.encrypt(json, pwd)
                                    }
                                    WebDavSyncClient.uploadBackup(webDavConfig, encBytes)
                                } catch (t: Throwable) {
                                    SyncResult.Failure("加密或上传失败：${t.message}")
                                }
                                statusMsg = when (res) {
                                    is SyncResult.Success -> {
                                        onWebDavSynced(System.currentTimeMillis())
                                        res.message
                                    }
                                    is SyncResult.Failure -> res.message
                                }
                                busy = false
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(text = "立即上传云端", fontSize = 13.sp)
                    }
                    Button(
                        onClick = {
                            if (busy) return@Button
                            val pwd = encPassInput.trim()
                            if (pwd.isEmpty()) {
                                statusMsg = "请先填写备份加密密码再从 WebDAV 恢复"
                                showWebDavEditor = true
                                return@Button
                            }
                            scope.launch {
                                busy = true
                                statusMsg = "正在从 WebDAV 下载并解密..."
                                val res = WebDavSyncClient.downloadBackup(webDavConfig)
                                statusMsg = when (res) {
                                    is SyncResult.Failure -> res.message
                                    is SyncResult.Success -> {
                                        try {
                                            val bytes = res.bytes ?: throw IllegalStateException("空备份数据")
                                            val summary = withContext(Dispatchers.IO) {
                                                val json = BackupCrypto.decrypt(bytes, pwd)
                                                BillTransferManager.restoreSnapshotJson(json, repository)
                                            }
                                            "WebDAV 恢复成功：合并导入 ${summary.importedCount} 条，跳过重复 ${summary.skippedCount} 条"
                                        } catch (t: Throwable) {
                                            "WebDAV 解密失败（请检查加密密码）：${t.message}"
                                        }
                                    }
                                }
                                busy = false
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(text = "从云端恢复", fontSize = 13.sp)
                    }
                }

                BasicComponent(
                    title = "本地加密文件备份 / 恢复",
                    summary = if (showLocalBackupActions) "点击收起" else "导出或恢复 AES-256 本地加密快照文件（点击展开）",
                    onClick = { showLocalBackupActions = !showLocalBackupActions }
                )

                if (showLocalBackupActions) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                if (!busy) exportEncLauncher.launch("LspLedger_$dateTag.lspledger.enc")
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(text = "导出加密文件", fontSize = 13.sp)
                        }
                        Button(
                            onClick = {
                                if (!busy) importEncLauncher.launch(arrayOf("*/*"))
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(text = "从文件恢复", fontSize = 13.sp)
                        }
                    }
                }

                AnimatedVisibility(
                    visible = statusMsg != null,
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
                    Text(
                        text = statusMsg.orEmpty(),
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}
