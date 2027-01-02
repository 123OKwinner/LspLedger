package com.lspledger.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lspledger.app.BuildConfig
import com.lspledger.app.XposedStatus
import com.lspledger.app.data.AppLogStore
import com.lspledger.app.data.AppPreferences
import com.lspledger.app.data.AppUpdateChecker
import com.lspledger.app.data.CategoryEntity
import com.lspledger.app.data.CustomRuleEntity
import com.lspledger.app.data.LedgerRepository
import com.lspledger.app.data.TransactionItem
import com.lspledger.app.data.UpdateCheckResult
import com.lspledger.app.data.WebDavConfig
import com.lspledger.app.data.WebDavSyncInterval
import com.lspledger.app.overlay.SuperIslandNotifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.extra.SuperArrow
import top.yukonga.miuix.kmp.extra.SuperSwitch
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

@Composable
fun SettingsPage(
    outerPadding: PaddingValues,
    xposedStatus: XposedStatus,
    overlayOpaque: Boolean,
    autoRecordToastOnly: Boolean,
    isCategoryLocked: Boolean = false,
    canOverlay: Boolean,
    categories: List<CategoryEntity>,
    transactions: List<TransactionItem>,
    customRules: List<CustomRuleEntity>,
    webDavConfig: WebDavConfig,
    webDavSyncInterval: WebDavSyncInterval,
    lastWebDavSyncAt: Long,
    repository: LedgerRepository,
    onToggleOpaque: (Boolean) -> Unit,
    onToggleAutoRecordToastOnly: (Boolean) -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenCategoryManager: () -> Unit,
    onSaveWebDavConfig: (String, String, String, String) -> Unit,
    onChangeSyncInterval: (WebDavSyncInterval) -> Unit,
    onWebDavSynced: (Long) -> Unit,
    onReopenOnboarding: () -> Unit,
    onShowUpdateResult: (UpdateCheckResult) -> Unit = {}
) {
    val scrollBehavior = MiuixScrollBehavior()
    Scaffold(
        topBar = {
            TopAppBar(
                title = "设置",
                scrollBehavior = scrollBehavior
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .overScrollVertical()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = PaddingValues(
                top = innerPadding.calculateTopPadding() + 8.dp,
                bottom = outerPadding.calculateBottomPadding() + 92.dp,
                start = 12.dp,
                end = 12.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "setup_title") { SmallTitle(text = "一 · 首次使用必做（权限与激活）") }
            item(key = "setup_card") {
                val ctxForRoot = LocalContext.current
                val rootScope = rememberCoroutineScope()
                val appPrefs = remember { AppPreferences(ctxForRoot) }
                val ignoringBatteryOpt = remember {
                    val pm = ctxForRoot.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                    pm?.isIgnoringBatteryOptimizations(ctxForRoot.packageName) == true
                }
                var rootGranted by remember { mutableStateOf(appPrefs.isRootSetupGranted() || ignoringBatteryOpt) }
                var bootAutoStart by remember { mutableStateOf(appPrefs.isBootAutoStartEnabled()) }

                Card(modifier = Modifier.fillMaxWidth()) {
                    BasicComponent(
                        title = if (xposedStatus.active) "1. LSPosed 模块已激活" else "1. 请先激活 LSPosed 模块",
                        summary = if (xposedStatus.active) {
                            "${xposedStatus.frameworkName} ${xposedStatus.frameworkVersion} · 已作用域 ${xposedStatus.scopeCount} 个支付应用"
                        } else {
                            "打开 LSPosed 管理器启用本模块，勾选微信 / 支付宝 / 云闪付并重启"
                        },
                        endActions = {
                            SetupStatusPill(granted = xposedStatus.active, okText = "已激活", pendingText = "未激活")
                        }
                    )
                    BasicComponent(
                        title = "2. 悬浮窗权限",
                        summary = if (canOverlay) "已授予（支付后可即时弹出记账窗）" else "未授予，点击前往开启",
                        onClick = onOpenOverlaySettings,
                        endActions = {
                            SetupStatusPill(granted = canOverlay, okText = "已授予", pendingText = "去开启")
                        }
                    )
                    BasicComponent(
                        title = "3. 一键 Root 后台防杀与自启动授权",
                        summary = "自动授予省电白名单、开机自启与 HyperOS 后台弹出界面权限",
                        onClick = {
                            rootScope.launch(Dispatchers.IO) {
                                val pkg = ctxForRoot.packageName
                                val cmd = listOf(
                                    "dumpsys deviceidle whitelist +$pkg",
                                    "appops set --user 0 $pkg RUN_IN_BACKGROUND allow",
                                    "appops set --user 0 $pkg RUN_ANY_IN_BACKGROUND allow",
                                    "appops set --user 0 $pkg SYSTEM_ALERT_WINDOW allow",
                                    "appops set --user 0 $pkg BOOT_COMPLETED allow",
                                    "appops set --user 0 $pkg 10021 allow",
                                    "appops set --uid $pkg 10021 allow",
                                    "appops set --user 0 $pkg 10008 allow",
                                    "appops set --uid $pkg 10008 allow",
                                    "pm grant --user 0 $pkg android.permission.POST_NOTIFICATIONS",
                                    "appops set --user 0 $pkg POST_NOTIFICATION allow",
                                    "appops set --uid $pkg POST_NOTIFICATION allow",
                                    "appops set --user 0 $pkg POST_PROMOTED_NOTIFICATIONS allow"
                                ).joinToString("; ")
                                val ok = runCatching {
                                    val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
                                    p.waitFor() == 0
                                }.getOrDefault(false)
                                withContext(Dispatchers.Main) {
                                    rootGranted = ok
                                    if (ok) appPrefs.setRootSetupGranted(true)
                                    Toast.makeText(
                                        ctxForRoot,
                                        if (ok) "Root 后台防杀与自启动权限已全部授予" else "未获取到 Root 权限，请检查 Magisk/KernelSU 授权",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        },
                        endActions = {
                            SetupStatusPill(granted = rootGranted, okText = "已授权", pendingText = "去授权")
                        }
                    )
                    SuperSwitch(
                        title = "4. 开机自启动",
                        summary = if (bootAutoStart) "已开启：手机重启后自动恢复后台状态与未完成同步" else "已关闭",
                        checked = bootAutoStart,
                        onCheckedChange = { enabled ->
                            bootAutoStart = enabled
                            appPrefs.setBootAutoStartEnabled(enabled)
                            Toast.makeText(
                                ctxForRoot,
                                if (enabled) "已开启开机自启动" else "已关闭开机自启动",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    )
                    SuperArrow(
                        title = "5. 重新打开新手引导向导",
                        summary = "一步步检查 LSPosed、悬浮窗与本地 AI 模型配置",
                        onClick = onReopenOnboarding
                    )
                }
            }

            item(key = "auto_title") { SmallTitle(text = "二 · 记账方式、外观与分类") }
            item(key = "auto_card") {
                val autoCtx = LocalContext.current
                val islandMode = remember(autoRecordToastOnly) {
                    SuperIslandNotifier.detectSupport(autoCtx)
                }
                Card(modifier = Modifier.fillMaxWidth()) {
                    BasicComponent(
                        title = "AI 识别后的入账方式",
                        summary = if (autoRecordToastOnly) {
                            "全自动记账：当前设备支持「${islandMode.label}」，入账后自动提示（不支持灵动岛的设备自动降级为 Toast）"
                        } else {
                            "手动确认：弹出底部记账窗，核对后点击确认再入账"
                        }
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                    ) {
                        MiuixSegmentedSwitch(
                            options = listOf("手动弹窗确认", "全自动记账"),
                            selectedIndex = if (autoRecordToastOnly) 1 else 0,
                            accentColor = LedgerColors.IncomeGreen,
                            onSelect = { idx -> onToggleAutoRecordToastOnly(idx == 1) }
                        )
                    }
                    SuperArrow(
                        title = "自定义分类与图标",
                        summary = if (isCategoryLocked) {
                            "当前为特化 0.5B 模型，已锁定内置分类以保证识别准确率（切换其他模型可编辑）"
                        } else {
                            "共 ${categories.size} 个分类，支持增删改名称、颜色与矢量图标"
                        },
                        enabled = !isCategoryLocked,
                        onClick = if (isCategoryLocked) null else onOpenCategoryManager
                    )
                    SuperSwitch(
                        title = "底部记账弹窗不透明模式",
                        summary = "开启为高可读纯色底，关闭为透明毛玻璃",
                        checked = overlayOpaque,
                        onCheckedChange = onToggleOpaque
                    )
                }
            }

            item(key = "data_sync") {
                DataSyncSection(
                    repository = repository,
                    categories = categories,
                    transactions = transactions,
                    customRules = customRules,
                    webDavConfig = webDavConfig,
                    webDavSyncInterval = webDavSyncInterval,
                    lastWebDavSyncAt = lastWebDavSyncAt,
                    onSaveWebDavConfig = onSaveWebDavConfig,
                    onChangeSyncInterval = onChangeSyncInterval,
                    onWebDavSynced = onWebDavSynced
                )
            }

            item(key = "diag_log_title") { SmallTitle(text = "五 · 诊断日志与反馈") }
            item(key = "diag_log_card") {
                val logCtx = LocalContext.current
                val logScope = rememberCoroutineScope()
                var showLogs by remember { mutableStateOf(false) }
                var logText by remember { mutableStateOf("") }
                val logScrollState = rememberScrollState()
                val exportDiagJsonLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.CreateDocument("application/json")
                ) { uri ->
                    if (uri == null) return@rememberLauncherForActivityResult
                    logScope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            runCatching {
                                val json = AppLogStore.exportSanitizedFeedbackJson(logCtx)
                                logCtx.contentResolver.openOutputStream(uri)?.use { out ->
                                    out.write(json.toByteArray(Charsets.UTF_8))
                                } ?: error("无法写入文件")
                            }
                        }
                        Toast.makeText(
                            logCtx,
                            if (ok.isSuccess) "已导出脱敏诊断日志 (.json)" else "导出失败：${ok.exceptionOrNull()?.message}",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                Card(modifier = Modifier.fillMaxWidth()) {
                    BasicComponent(
                        title = "查看与导出脱敏诊断日志",
                        summary = "已自动脱敏微信号、昵称、手机号、金额、交易单号与密码，可安全发给开发者排查问题",
                        onClick = {
                            showLogs = !showLogs
                            if (showLogs) {
                                logText = AppLogStore.exportSanitizedFeedbackReport(logCtx)
                            }
                        }
                    )
                    if (showLogs) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(240.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MiuixTheme.colorScheme.surfaceVariant)
                                    .verticalScroll(logScrollState)
                                    .padding(10.dp)
                            ) {
                                Text(
                                    text = logText.ifBlank { "暂无运行日志" },
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MiuixTheme.colorScheme.onSurface
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        val ts = SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date())
                                        exportDiagJsonLauncher.launch("LspLedger_diag_$ts.json")
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(text = "导出 JSON", fontSize = 13.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                                }
                                Button(
                                    onClick = {
                                        logText = AppLogStore.exportSanitizedFeedbackReport(logCtx)
                                        val cm = logCtx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("LspLedgerSanitizedLog", logText))
                                        Toast.makeText(logCtx, "已复制脱敏诊断报告", Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(text = "复制报告", fontSize = 13.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                                }
                                Button(
                                    onClick = {
                                        AppLogStore.clear(logCtx)
                                        logText = "日志已清空"
                                    },
                                    modifier = Modifier.weight(0.65f)
                                ) {
                                    Text(text = "清空", fontSize = 13.sp, maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }
            }

            item(key = "about_update_title") { SmallTitle(text = "六 · 关于项目与检查更新") }
            item(key = "about_update_card") {
                val aboutCtx = LocalContext.current
                val aboutScope = rememberCoroutineScope()
                val aboutPrefs = remember { AppPreferences(aboutCtx) }
                var autoCheckUpdate by remember { mutableStateOf(aboutPrefs.isAutoCheckUpdateEnabled()) }
                var checkingUpdate by remember { mutableStateOf(false) }

                Card(modifier = Modifier.fillMaxWidth()) {
                    BasicComponent(
                        title = "GitHub 开源项目地址",
                        summary = AppUpdateChecker.REPO_DISPLAY,
                        onClick = {
                            runCatching {
                                aboutCtx.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(AppUpdateChecker.REPO_URL))
                                )
                            }.onFailure {
                                Toast.makeText(aboutCtx, "无法打开浏览器", Toast.LENGTH_SHORT).show()
                            }
                        },
                        endActions = {
                            LiquidGlassPill(
                                accentColor = MiuixTheme.colorScheme.primary,
                                selected = true,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                onClick = {
                                    val cm = aboutCtx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("LspLedgerGitHub", AppUpdateChecker.REPO_URL))
                                    Toast.makeText(aboutCtx, "已复制 GitHub 项目地址", Toast.LENGTH_SHORT).show()
                                }
                            ) {
                                Text(
                                    text = "复制",
                                    fontSize = 11.sp,
                                    color = MiuixTheme.colorScheme.primary,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    )
                    SuperArrow(
                        title = if (checkingUpdate) "正在检查更新..." else "检查更新",
                        summary = "当前版本 v${BuildConfig.VERSION_NAME} · 同时检查 APP 与 0.5B 记账特化模型更新",
                        enabled = !checkingUpdate,
                        onClick = {
                            if (checkingUpdate) return@SuperArrow
                            checkingUpdate = true
                            aboutScope.launch {
                                val res = AppUpdateChecker.checkLatest(aboutCtx)
                                checkingUpdate = false
                                if (!res.ok) {
                                    Toast.makeText(aboutCtx, res.error ?: "检查更新失败", Toast.LENGTH_LONG).show()
                                } else if (res.hasAnyUpdate) {
                                    onShowUpdateResult(res)
                                } else {
                                    Toast.makeText(
                                        aboutCtx,
                                        "已是最新版本 ${res.latestTag}（APP 与 0.5B 特化模型均为最新）",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    )
                    SuperSwitch(
                        title = "启动时提示更新",
                        summary = if (autoCheckUpdate) {
                            "已开启：发现新版 APP 或新版 0.5B 记账特化模型时自动弹窗提醒"
                        } else {
                            "已关闭：仅手动点击「检查更新」时联网检测"
                        },
                        checked = autoCheckUpdate,
                        onCheckedChange = { enabled ->
                            autoCheckUpdate = enabled
                            aboutPrefs.setAutoCheckUpdateEnabled(enabled)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun SetupStatusPill(
    granted: Boolean,
    okText: String,
    pendingText: String
) {
    val accent = if (granted) LedgerColors.IncomeGreen else LedgerColors.ExpenseRed
    LiquidGlassPill(
        accentColor = accent,
        selected = granted,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(
            text = if (granted) okText else pendingText,
            fontSize = 11.sp,
            color = accent
        )
    }
}
