package com.lspledger.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DonutLarge
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lspledger.app.data.AiConfig
import com.lspledger.app.data.AppPreferences
import com.lspledger.app.data.CategoryEntity
import com.lspledger.app.data.CorrectionLogItem
import com.lspledger.app.data.CustomRuleEntity
import com.lspledger.app.data.DailyStat
import com.lspledger.app.data.LedgerEventBus
import com.lspledger.app.data.LedgerRepository
import com.lspledger.app.data.LocalAiBackend
import com.lspledger.app.data.RawEventItem
import com.lspledger.app.data.RecordType
import com.lspledger.app.data.TransactionItem
import com.lspledger.app.data.WebDavConfig
import com.lspledger.app.data.WebDavSyncInterval
import com.lspledger.app.data.formatCents
import com.lspledger.app.engine.LocalKotlinRuleEngine
import com.lspledger.app.sync.WebDavAutoSync
import com.lspledger.app.ui.AddRecordOverlay
import com.lspledger.app.ui.CategoryIcons
import com.lspledger.app.ui.CategoryManagerOverlay
import com.lspledger.app.ui.DataSyncSection
import com.lspledger.app.ui.LedgerColors
import com.lspledger.app.ui.LspLedgerTheme
import com.lspledger.app.ui.RulesAiSection
import com.lspledger.app.ui.StatsSection
import com.lspledger.app.ui.WeeklyExpenseTrendCard
import com.lspledger.app.ui.formatTimeShort
import com.lspledger.app.ui.parseHexColor
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.FloatingActionButton
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.NavigationItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.extra.SuperArrow
import top.yukonga.miuix.kmp.extra.SuperSwitch
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import java.util.Calendar

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LspLedgerTheme {
                LspLedgerRootScreen()
            }
        }
    }
}

/**
 * 1:1 AsteriskNG Miuix shell architecture:
 * - Outer Scaffold with floating HyperOS pill navigation dock
 * - HorizontalPager keeping all 4 pages alive for 120fps swipe & tap transitions
 * - Each page owns its own Scaffold + MiuixScrollBehavior collapsing TopAppBar + overScrollVertical
 * - Pure native Miuix surface / surfaceContainer Card hierarchy
 */
@Composable
private fun LspLedgerRootScreen() {
    val context = LocalContext.current
    val repository = remember { LedgerRepository(context) }
    val appPrefs = remember { AppPreferences(context) }
    val scope = rememberCoroutineScope()

    val categories by repository.categories.collectAsState()
    val transactions by repository.transactions.collectAsState()
    val daily7Stats by repository.daily7Stats.collectAsState()
    val daily30Stats by repository.daily30Stats.collectAsState()
    val rawEvents by repository.rawEvents.collectAsState()
    val customRules by repository.customRules.collectAsState()
    val correctionLogs by repository.correctionLogs.collectAsState()
    val silentAutoRecord by appPrefs.silentAutoRecord.collectAsState()
    val overlayOpaque by appPrefs.overlayOpaque.collectAsState()
    val localSlmEnabled by appPrefs.localSlmEnabled.collectAsState()
    val slmPriorityFirst by appPrefs.slmPriorityFirst.collectAsState()
    val localAiBackend by appPrefs.localAiBackend.collectAsState()
    val aiConfig by appPrefs.aiConfig.collectAsState()
    val webDavConfig by appPrefs.webDavConfig.collectAsState()
    val webDavSyncInterval by appPrefs.webDavSyncInterval.collectAsState()
    val lastWebDavSyncAt by appPrefs.lastWebDavSyncAt.collectAsState()
    val xposedStatus by LspLedgerApp.xposedStatus.collectAsState()
    val ruleEngine = remember { LocalKotlinRuleEngine() }

    var canOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }

    LaunchedEffect(Unit) {
        repository.refreshAll()
        WebDavAutoSync.checkPeriodicSync(context)
        LedgerEventBus.changes.collect {
            repository.refreshAll()
        }
    }

    val navItems = remember {
        listOf(
            NavigationItem("账单", Icons.AutoMirrored.Rounded.ReceiptLong),
            NavigationItem("统计", Icons.Rounded.DonutLarge),
            NavigationItem("AI 识别", Icons.Rounded.AutoAwesome),
            NavigationItem("设置", Icons.Rounded.Settings)
        )
    }

    val pagerState = rememberPagerState(initialPage = 0, pageCount = { navItems.size })
    var showAddSheet by remember { mutableStateOf(false) }
    var editingItem by remember { mutableStateOf<TransactionItem?>(null) }
    var lastSheetItem by remember { mutableStateOf<TransactionItem?>(null) }
    var sheetSessionKey by remember { mutableIntStateOf(0) }
    var showCategoryManager by remember { mutableStateOf(false) }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.collect { page ->
            if (page == 3) {
                canOverlay = Settings.canDrawOverlays(context)
            }
        }
    }

    val monthBounds = remember {
        Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    val monthTransactions = remember(transactions) {
        transactions.filter { it.occurredAt >= monthBounds }
    }
    val monthExpenseCents = remember(monthTransactions) {
        monthTransactions.filter { it.type == RecordType.EXPENSE }.sumOf { it.amountCents }
    }
    val monthIncomeCents = remember(monthTransactions) {
        monthTransactions.filter { it.type == RecordType.INCOME }.sumOf { it.amountCents }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.surface)
    ) {
        Scaffold(
            bottomBar = {
                val currentPage by remember { derivedStateOf { pagerState.currentPage } }
                AsteriskFloatingPillNavBar(
                    items = navItems,
                    selectedIndex = currentPage,
                    onSelect = { index ->
                        if (index != pagerState.currentPage) {
                            scope.launch {
                                pagerState.animateScrollToPage(
                                    page = index,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = Spring.StiffnessMediumLow
                                    )
                                )
                            }
                        }
                    }
                )
            },
            floatingActionButton = {
                val showFab by remember { derivedStateOf { pagerState.currentPage == 0 } }
                AnimatedVisibility(
                    visible = showFab,
                    enter = fadeIn(tween(180)) + scaleIn(
                        initialScale = 0.85f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMedium
                        )
                    ),
                    exit = fadeOut(tween(140)) + scaleOut(targetScale = 0.85f)
                ) {
                    FloatingActionButton(
                        onClick = {
                            editingItem = null
                            lastSheetItem = null
                            sheetSessionKey++
                            showAddSheet = true
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = "记一笔",
                            tint = MiuixTheme.colorScheme.onPrimary
                        )
                    }
                }
            }
        ) { outerPadding ->
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 3,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                when (page) {
                    0 -> BillsPage(
                        outerPadding = outerPadding,
                        monthExpenseCents = monthExpenseCents,
                        monthIncomeCents = monthIncomeCents,
                        monthTxCount = monthTransactions.size,
                        xposedActive = xposedStatus.active,
                        daily7Stats = daily7Stats,
                        transactions = transactions,
                        onEditItem = { item ->
                            editingItem = item
                            lastSheetItem = item
                            sheetSessionKey++
                            showAddSheet = false
                        },
                        onDeleteItem = { id ->
                            scope.launch { repository.deleteTransaction(id) }
                        }
                    )

                    1 -> StatsPage(
                        outerPadding = outerPadding,
                        repository = repository,
                        transactions = transactions,
                        daily7Stats = daily7Stats,
                        daily30Stats = daily30Stats
                    )

                    2 -> RulesAiPage(
                        outerPadding = outerPadding,
                        ruleEngine = ruleEngine,
                        aiConfig = aiConfig,
                        localSlmEnabled = localSlmEnabled,
                        localAiBackend = localAiBackend,
                        categories = categories,
                        rawEvents = rawEvents,
                        onToggleLocalSlm = { appPrefs.setLocalSlmEnabled(it) },
                        onChangeLocalAiBackend = { appPrefs.setLocalAiBackend(it) },
                        onSaveHabitPrompt = { habit ->
                            appPrefs.saveAiConfig(aiConfig.baseUrl, aiConfig.model, aiConfig.apiKey, habit)
                        }
                    )

                    else -> SettingsPage(
                        outerPadding = outerPadding,
                        xposedStatus = xposedStatus,
                        silentAutoRecord = silentAutoRecord,
                        overlayOpaque = overlayOpaque,
                        canOverlay = canOverlay,
                        categories = categories,
                        transactions = transactions,
                        customRules = customRules,
                        webDavConfig = webDavConfig,
                        webDavSyncInterval = webDavSyncInterval,
                        lastWebDavSyncAt = lastWebDavSyncAt,
                        repository = repository,
                        onToggleSilent = { appPrefs.setSilentAutoRecord(it) },
                        onToggleOpaque = { appPrefs.setOverlayOpaque(it) },
                        onOpenOverlaySettings = {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                            context.startActivity(intent)
                        },
                        onOpenCategoryManager = { showCategoryManager = true },
                        onSaveWebDavConfig = { url, user, pass, encPass ->
                            appPrefs.saveWebDavConfig(url, user, pass, encPass)
                        },
                        onChangeSyncInterval = { appPrefs.setWebDavSyncInterval(it) },
                        onWebDavSynced = { appPrefs.setLastWebDavSyncAt(it) }
                    )
                }
            }
        }

        val sheetVisible = showAddSheet || editingItem != null
        AddRecordOverlay(
            visible = sheetVisible,
            sessionKey = sheetSessionKey,
            categories = categories,
            initialItem = lastSheetItem,
            onDismiss = {
                showAddSheet = false
                editingItem = null
            },
            onSave = { type, amountCents, categoryId, tags, note ->
                val targetEdit = editingItem
                scope.launch {
                    if (targetEdit == null) {
                        repository.addTransaction(
                            type = type,
                            amountCents = amountCents,
                            categoryId = categoryId,
                            tags = tags,
                            note = note
                        )
                    } else {
                        val newCatName = categories.firstOrNull { it.id == categoryId }?.name
                        repository.updateTransaction(
                            id = targetEdit.id,
                            type = type,
                            amountCents = amountCents,
                            categoryId = categoryId,
                            tags = tags,
                            note = note,
                            oldCategoryName = targetEdit.categoryName,
                            newCategoryName = newCatName
                        )
                    }
                    showAddSheet = false
                    editingItem = null
                }
            }
        )

        CategoryManagerOverlay(
            visible = showCategoryManager,
            categories = categories,
            onDismiss = { showCategoryManager = false },
            onAddCategory = { name, type, colorHex, iconKey ->
                scope.launch { repository.addCategory(name, type, colorHex, iconKey) }
            },
            onUpdateCategory = { id, name, colorHex, iconKey ->
                scope.launch { repository.updateCategory(id, name, colorHex, iconKey) }
            },
            onDeleteCategory = { id ->
                scope.launch { repository.deleteCategory(id) }
            }
        )
    }
}

@Composable
private fun AsteriskFloatingPillNavBar(
    items: List<NavigationItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(
                    elevation = 12.dp,
                    shape = RoundedCornerShape(999.dp),
                    ambientColor = Color.Black.copy(alpha = 0.08f),
                    spotColor = Color.Black.copy(alpha = 0.12f)
                )
                .clip(RoundedCornerShape(999.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer)
                .padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items.forEachIndexed { index, item ->
                val selected = index == selectedIndex
                val pillBg by animateColorAsState(
                    targetValue = if (selected) {
                        MiuixTheme.colorScheme.primary.copy(alpha = 0.12f)
                    } else {
                        Color.Transparent
                    },
                    animationSpec = tween(180, easing = FastOutSlowInEasing),
                    label = "pillBg_$index"
                )
                val tint by animateColorAsState(
                    targetValue = if (selected) {
                        MiuixTheme.colorScheme.primary
                    } else {
                        MiuixTheme.colorScheme.onSurfaceVariantSummary
                    },
                    animationSpec = tween(180, easing = FastOutSlowInEasing),
                    label = "pillTint_$index"
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(999.dp))
                        .background(pillBg)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onSelect(index) }
                        )
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Icon(
                        imageVector = item.icon,
                        contentDescription = item.label,
                        tint = tint,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = item.label,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = tint
                    )
                }
            }
        }
    }
}

@Composable
private fun BillsPage(
    outerPadding: PaddingValues,
    monthExpenseCents: Long,
    monthIncomeCents: Long,
    monthTxCount: Int,
    xposedActive: Boolean,
    daily7Stats: List<DailyStat>,
    transactions: List<TransactionItem>,
    onEditItem: (TransactionItem) -> Unit,
    onDeleteItem: (Long) -> Unit
) {
    val scrollBehavior = MiuixScrollBehavior()
    var visibleCount by remember { mutableIntStateOf(15) }
    val shownTransactions = remember(transactions, visibleCount) {
        transactions.take(visibleCount)
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = "账单",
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
            item(key = "hero") {
                HeroSummaryCard(
                    monthExpenseCents = monthExpenseCents,
                    monthIncomeCents = monthIncomeCents,
                    xposedActive = xposedActive,
                    txCount = monthTxCount
                )
            }
            item(key = "weekly_trend") {
                WeeklyExpenseTrendCard(daily7Stats = daily7Stats)
            }
            item(key = "tx_title") {
                SmallTitle(text = "最近账单（显示 ${shownTransactions.size} / ${transactions.size}）")
            }
            if (transactions.isEmpty()) {
                item(key = "tx_empty") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        BasicComponent(
                            title = "还没有账单记录",
                            summary = "点击右下角「+」手动记一笔，或在微信/支付宝完成交易后自动入账"
                        )
                    }
                }
            } else {
                items(shownTransactions, key = { it.id }) { item ->
                    TransactionRowCard(
                        item = item,
                        onEdit = { onEditItem(item) },
                        onDelete = { onDeleteItem(item.id) }
                    )
                }
                if (transactions.size > 15) {
                    item(key = "tx_more") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (visibleCount < transactions.size) {
                                top.yukonga.miuix.kmp.basic.Button(
                                    onClick = { visibleCount += 30 },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        text = "查看更多（还有 ${transactions.size - visibleCount} 条）",
                                        fontSize = 13.sp
                                    )
                                }
                            }
                            if (visibleCount > 15) {
                                top.yukonga.miuix.kmp.basic.Button(
                                    onClick = { visibleCount = 15 },
                                    modifier = Modifier.weight(0.6f)
                                ) {
                                    Text(text = "收起", fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatsPage(
    outerPadding: PaddingValues,
    repository: LedgerRepository,
    transactions: List<TransactionItem>,
    daily7Stats: List<DailyStat>,
    daily30Stats: List<DailyStat>
) {
    val scrollBehavior = MiuixScrollBehavior()
    Scaffold(
        topBar = {
            TopAppBar(
                title = "统计",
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
            item(key = "stats") {
                StatsSection(
                    repository = repository,
                    transactions = transactions,
                    daily7Stats = daily7Stats,
                    daily30Stats = daily30Stats
                )
            }
        }
    }
}

@Composable
private fun RulesAiPage(
    outerPadding: PaddingValues,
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
    val scrollBehavior = MiuixScrollBehavior()
    Scaffold(
        topBar = {
            TopAppBar(
                title = "AI 识别",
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
            item(key = "rules_ai") {
                RulesAiSection(
                    ruleEngine = ruleEngine,
                    aiConfig = aiConfig,
                    localSlmEnabled = localSlmEnabled,
                    localAiBackend = localAiBackend,
                    categories = categories,
                    rawEvents = rawEvents,
                    onToggleLocalSlm = onToggleLocalSlm,
                    onChangeLocalAiBackend = onChangeLocalAiBackend,
                    onSaveHabitPrompt = onSaveHabitPrompt
                )
            }
        }
    }
}

@Composable
private fun SettingsPage(
    outerPadding: PaddingValues,
    xposedStatus: XposedStatus,
    silentAutoRecord: Boolean,
    overlayOpaque: Boolean,
    canOverlay: Boolean,
    categories: List<CategoryEntity>,
    transactions: List<TransactionItem>,
    customRules: List<CustomRuleEntity>,
    webDavConfig: WebDavConfig,
    webDavSyncInterval: WebDavSyncInterval,
    lastWebDavSyncAt: Long,
    repository: LedgerRepository,
    onToggleSilent: (Boolean) -> Unit,
    onToggleOpaque: (Boolean) -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenCategoryManager: () -> Unit,
    onSaveWebDavConfig: (String, String, String, String) -> Unit,
    onChangeSyncInterval: (WebDavSyncInterval) -> Unit,
    onWebDavSynced: (Long) -> Unit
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
            item(key = "lsposed_title") { SmallTitle(text = "LSPosed 模块") }
            item(key = "lsposed_card") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    BasicComponent(
                        title = if (xposedStatus.active) "LSPosed 已激活" else "LSPosed 未激活",
                        summary = if (xposedStatus.active) {
                            "${xposedStatus.frameworkName} ${xposedStatus.frameworkVersion} · API ${xposedStatus.apiVersion} · 作用域 ${xposedStatus.scopeCount} 个"
                        } else {
                            "请在 LSPosed 管理器中启用模块并勾选微信 / 支付宝 / 云闪付"
                        }
                    )
                }
            }

            item(key = "auto_title") { SmallTitle(text = "弹窗与分类") }
            item(key = "auto_card") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    SuperSwitch(
                        title = "底部悬浮窗不透明模式",
                        summary = "每次捕获账单均弹窗确认；开启后为纯色不透明背景，关闭后为毛玻璃",
                        checked = overlayOpaque,
                        onCheckedChange = onToggleOpaque
                    )
                    SuperArrow(
                        title = "悬浮窗权限",
                        summary = if (canOverlay) "已授予" else "未授予，点击前往开启",
                        onClick = onOpenOverlaySettings
                    )
                    val ctxForRoot = LocalContext.current
                    val rootScope = rememberCoroutineScope()
                    SuperArrow(
                        title = "一键 Root 后台防杀与即时弹窗授权",
                        summary = "通过 su 自动授予省电白名单、后台弹出界面(HyperOS)与自启动权限",
                        onClick = {
                            rootScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                val pkg = ctxForRoot.packageName
                                val cmd = listOf(
                                    "dumpsys deviceidle whitelist +$pkg",
                                    "appops set $pkg RUN_IN_BACKGROUND allow",
                                    "appops set $pkg RUN_ANY_IN_BACKGROUND allow",
                                    "appops set $pkg SYSTEM_ALERT_WINDOW allow",
                                    "appops set $pkg 10021 allow",
                                    "appops set $pkg 10008 allow"
                                ).joinToString("; ")
                                val ok = runCatching {
                                    val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
                                    p.waitFor() == 0
                                }.getOrDefault(false)
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                    android.widget.Toast.makeText(
                                        ctxForRoot,
                                        if (ok) "Root 后台防杀与 HyperOS 后台弹窗权限已全部授予" else "未获取到 Root 权限，请检查 Magisk/KernelSU 授权",
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    )
                    SuperArrow(
                        title = "自定义分类与图标管理",
                        summary = "共 ${categories.size} 个分类，支持增删改与自定义矢量图标",
                        onClick = onOpenCategoryManager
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

            item(key = "diag_log_title") { SmallTitle(text = "诊断与运行日志") }
            item(key = "diag_log_card") {
                val logCtx = LocalContext.current
                var showLogs by remember { mutableStateOf(false) }
                var logText by remember { mutableStateOf("") }
                Card(modifier = Modifier.fillMaxWidth()) {
                    BasicComponent(
                        title = "查看运行日志",
                        summary = "记录 Hook 投递、本地 AI 识别耗时与 WebDAV 同步状态（不含任何密码）",
                        onClick = {
                            showLogs = !showLogs
                            if (showLogs) {
                                logText = com.lspledger.app.data.AppLogStore.readRecentLines(logCtx)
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
                                    .height(200.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MiuixTheme.colorScheme.surfaceVariant)
                                    .padding(10.dp)
                            ) {
                                Text(
                                    text = logText.ifBlank { "暂无运行日志" },
                                    fontSize = 11.sp,
                                    color = MiuixTheme.colorScheme.onSurface
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                top.yukonga.miuix.kmp.basic.Button(
                                    onClick = {
                                        val sampleAlipay = "[ALIPAY_SYNC]\n你有一笔支出 | ¥14.90 | 向瑞幸咖啡(软件园店)付款14.90元 | 方式:余额宝\n" +
                                            "[{\"pl\":\"{\\\"homePageTitle\\\":\\\"你有一笔支出\\\",\\\"content\\\":\\\"向瑞幸咖啡(软件园店)付款14.90元\\\",\\\"money\\\":\\\"14.90\\\",\\\"extraInfo\\\":\\\"{\\\\\\\"assistMsg1\\\\\\\":\\\\\\\"余额宝\\\\\\\"}\\\"}\"}]"
                                        val b = android.os.Bundle().apply {
                                            putString(com.lspledger.app.ipc.BillIngestProvider.KEY_SOURCE, "ALIPAY_SYNC")
                                            putString(com.lspledger.app.ipc.BillIngestProvider.KEY_RAW_TEXT, sampleAlipay)
                                            putBoolean(com.lspledger.app.ipc.BillIngestProvider.KEY_BYPASS_DEDUP, true)
                                        }
                                        logCtx.contentResolver.call(
                                            com.lspledger.app.ipc.BillIngestProvider.CONTENT_URI,
                                            com.lspledger.app.ipc.BillIngestProvider.METHOD_INGEST_BILL,
                                            null,
                                            b
                                        )
                                        logText = com.lspledger.app.data.AppLogStore.readRecentLines(logCtx)
                                    },
                                    modifier = Modifier.weight(1.1f)
                                ) {
                                    Text(text = "模拟支付宝", fontSize = 12.sp)
                                }
                                top.yukonga.miuix.kmp.basic.Button(
                                    onClick = {
                                        logText = com.lspledger.app.data.AppLogStore.readRecentLines(logCtx)
                                        val cm = logCtx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                        cm.setPrimaryClip(android.content.ClipData.newPlainText("LspLedgerLog", logText))
                                        android.widget.Toast.makeText(logCtx, "日志已复制到剪贴板", android.widget.Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier.weight(0.9f)
                                ) {
                                    Text(text = "复制日志", fontSize = 12.sp)
                                }
                                top.yukonga.miuix.kmp.basic.Button(
                                    onClick = {
                                        com.lspledger.app.data.AppLogStore.clear(logCtx)
                                        logText = "日志已清空"
                                    },
                                    modifier = Modifier.weight(0.6f)
                                ) {
                                    Text(text = "清空", fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroSummaryCard(
    monthExpenseCents: Long,
    monthIncomeCents: Long,
    xposedActive: Boolean,
    txCount: Int
) {
    val statusColor = if (xposedActive) LedgerColors.IncomeGreen else LedgerColors.WarningAmber
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "本月支出 · $txCount 笔",
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(statusColor.copy(alpha = 0.14f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Text(
                        text = if (xposedActive) "LSPosed 运行中" else "模块未激活",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = statusColor
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "¥ ${formatCents(monthExpenseCents)}",
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
                color = LedgerColors.ExpenseRed
            )

            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(12.dp))

            Row(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "本月收入",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "¥ ${formatCents(monthIncomeCents)}",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = LedgerColors.IncomeGreen
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "本月结余",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "¥ ${formatCents(monthIncomeCents - monthExpenseCents)}",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun TransactionRowCard(
    item: TransactionItem,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val badgeColor = parseHexColor(item.categoryColorHex)
    val amountPrefix = if (item.type == RecordType.EXPENSE) "-" else "+"
    val amountColor = if (item.type == RecordType.EXPENSE) {
        LedgerColors.ExpenseRed
    } else {
        LedgerColors.IncomeGreen
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onEdit)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = CategoryIcons.resolve(item.categoryIconKey, item.categoryName),
                    contentDescription = item.categoryName,
                    tint = badgeColor,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(14.dp))
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = item.categoryName,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        item.tags.take(2).forEach { tag ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(MiuixTheme.colorScheme.surfaceVariant)
                                    .padding(horizontal = 6.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    text = tag,
                                    fontSize = 10.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                            }
                        }
                    }
                    val subtitle = buildString {
                        if (item.note.isNotEmpty()) {
                            append(item.note)
                            append(" · ")
                        }
                        append(formatTimeShort(item.occurredAt))
                    }
                    Text(
                        text = subtitle,
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "$amountPrefix¥${formatCents(item.amountCents)}",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = amountColor
                )
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "删除",
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier
                        .size(20.dp)
                        .clickable(onClick = onDelete)
                )
            }
        }
    }
}
