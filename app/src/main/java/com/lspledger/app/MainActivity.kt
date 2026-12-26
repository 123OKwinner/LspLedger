package com.lspledger.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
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
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lspledger.app.data.AppPreferences
import com.lspledger.app.data.LedgerEventBus
import com.lspledger.app.data.LedgerRepository
import com.lspledger.app.data.RecordType
import com.lspledger.app.data.TransactionItem
import com.lspledger.app.data.formatCents
import com.lspledger.app.engine.LocalKotlinRuleEngine
import com.lspledger.app.ui.AddRecordOverlay
import com.lspledger.app.ui.CategoryIcons
import com.lspledger.app.ui.CategoryManagerOverlay
import com.lspledger.app.ui.DataSyncSection
import com.lspledger.app.ui.GlassBackdrop
import com.lspledger.app.ui.GlassCard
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
import top.yukonga.miuix.kmp.basic.NavigationBar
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

@Composable
private fun LspLedgerRootScreen() {
    val context = LocalContext.current
    val repository = remember { LedgerRepository(context) }
    val appPrefs = remember { AppPreferences(context) }
    val scope = rememberCoroutineScope()

    val categories by repository.categories.collectAsState()
    val transactions by repository.transactions.collectAsState()
    val rawEvents by repository.rawEvents.collectAsState()
    val customRules by repository.customRules.collectAsState()
    val correctionLogs by repository.correctionLogs.collectAsState()
    val silentAutoRecord by appPrefs.silentAutoRecord.collectAsState()
    val overlayOpaque by appPrefs.overlayOpaque.collectAsState()
    val aiConfig by appPrefs.aiConfig.collectAsState()
    val webDavConfig by appPrefs.webDavConfig.collectAsState()
    val xposedStatus by LspLedgerApp.xposedStatus.collectAsState()
    val ruleEngine = remember { LocalKotlinRuleEngine() }

    var canOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }

    LaunchedEffect(Unit) {
        repository.refreshAll()
        LedgerEventBus.changes.collect {
            repository.refreshAll()
        }
    }

    val navItems = remember {
        listOf(
            NavigationItem("账单", Icons.AutoMirrored.Rounded.ReceiptLong),
            NavigationItem("统计", Icons.Rounded.DonutLarge),
            NavigationItem("规则 AI", Icons.Rounded.AutoAwesome),
            NavigationItem("设置", Icons.Rounded.Settings)
        )
    }

    var selectedTab by remember { mutableIntStateOf(0) }
    var showAddSheet by remember { mutableStateOf(false) }
    var editingItem by remember { mutableStateOf<TransactionItem?>(null) }
    var lastSheetItem by remember { mutableStateOf<TransactionItem?>(null) }
    var sheetSessionKey by remember { mutableIntStateOf(0) }
    var showCategoryManager by remember { mutableStateOf(false) }
    val scrollBehavior = MiuixScrollBehavior()

    LaunchedEffect(selectedTab) {
        if (selectedTab == 3) {
            canOverlay = Settings.canDrawOverlays(context)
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
    val daily7Stats = remember(transactions) {
        repository.computeLast7DaysStats(transactions)
    }
    val daily30Stats = remember(transactions) {
        repository.computeLast30DaysStats(transactions)
    }

    GlassBackdrop(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    color = Color.Transparent,
                    title = when (selectedTab) {
                        0 -> "账单"
                        1 -> "统计"
                        2 -> "规则与 AI"
                        else -> "设置"
                    },
                    scrollBehavior = scrollBehavior
                )
            },
            bottomBar = {
                NavigationBar {
                    navItems.forEachIndexed { index, item ->
                        val selected = selectedTab == index
                        val tint by animateColorAsState(
                            targetValue = if (selected) {
                                MiuixTheme.colorScheme.primary
                            } else {
                                MiuixTheme.colorScheme.onSurfaceVariantSummary
                            },
                            animationSpec = tween(140, easing = FastOutSlowInEasing),
                            label = "navTint"
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { selectedTab = index }
                                )
                                .padding(vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = item.label,
                                tint = tint,
                                modifier = Modifier.size(22.dp)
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
            },
            floatingActionButton = {
                AnimatedVisibility(
                    visible = selectedTab == 0,
                    enter = fadeIn(tween(150)) + scaleIn(
                        initialScale = 0.85f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMedium
                        )
                    ),
                    exit = fadeOut(tween(120)) + scaleOut(targetScale = 0.85f)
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
        ) { innerPadding ->
            val listPadding = PaddingValues(
                top = innerPadding.calculateTopPadding() + 8.dp,
                bottom = innerPadding.calculateBottomPadding() + 84.dp,
                start = 12.dp,
                end = 12.dp
            )

            // Restored directional horizontal slide + fade transition
            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = {
                    val forward = targetState > initialState
                    val slideIn = slideInHorizontally(
                        animationSpec = tween(220, easing = FastOutSlowInEasing),
                        initialOffsetX = { if (forward) it / 8 else -it / 8 }
                    ) + fadeIn(tween(200, easing = FastOutSlowInEasing))
                    val slideOut = slideOutHorizontally(
                        animationSpec = tween(200, easing = FastOutSlowInEasing),
                        targetOffsetX = { if (forward) -it / 8 else it / 8 }
                    ) + fadeOut(tween(160, easing = FastOutSlowInEasing))
                    slideIn togetherWith slideOut
                },
                label = "tabSlide",
                modifier = Modifier.fillMaxSize()
            ) { tab ->
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .overScrollVertical()
                        .nestedScroll(scrollBehavior.nestedScrollConnection),
                    contentPadding = listPadding,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    when (tab) {
                        0 -> {
                            item(key = "hero") {
                                HeroSummaryCard(
                                    monthExpenseCents = monthExpenseCents,
                                    monthIncomeCents = monthIncomeCents,
                                    xposedActive = xposedStatus.active,
                                    txCount = monthTransactions.size
                                )
                            }

                            item(key = "weekly_trend") {
                                WeeklyExpenseTrendCard(daily7Stats = daily7Stats)
                            }

                            item(key = "tx_title") { SmallTitle(text = "最近账单 (${transactions.size})") }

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
                                items(transactions, key = { it.id }) { item ->
                                    TransactionRowCard(
                                        item = item,
                                        onEdit = {
                                            editingItem = item
                                            lastSheetItem = item
                                            sheetSessionKey++
                                            showAddSheet = false
                                        },
                                        onDelete = {
                                            scope.launch { repository.deleteTransaction(item.id) }
                                        }
                                    )
                                }
                            }
                        }

                        1 -> {
                            item(key = "stats") {
                                StatsSection(
                                    repository = repository,
                                    transactions = transactions,
                                    daily7Stats = daily7Stats,
                                    daily30Stats = daily30Stats
                                )
                            }
                        }

                        2 -> {
                            item(key = "rules_ai") {
                                RulesAiSection(
                                    ruleEngine = ruleEngine,
                                    aiConfig = aiConfig,
                                    categories = categories,
                                    customRules = customRules,
                                    rawEvents = rawEvents,
                                    correctionLogs = correctionLogs,
                                    onSaveAiConfig = { url, model, key ->
                                        appPrefs.saveAiConfig(url, model, key)
                                    },
                                    onAddRule = { rule ->
                                        scope.launch { repository.addCustomRule(rule) }
                                    },
                                    onToggleRule = { id, enabled ->
                                        scope.launch { repository.toggleCustomRule(id, enabled) }
                                    },
                                    onDeleteRule = { id ->
                                        scope.launch { repository.deleteCustomRule(id) }
                                    },
                                    onRefreshAll = {
                                        scope.launch { repository.refreshAll() }
                                    }
                                )
                            }
                        }

                        else -> {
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

                            item(key = "auto_title") { SmallTitle(text = "自动入账与交互") }
                            item(key = "auto_card") {
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    SuperSwitch(
                                        title = "高置信度静默自动入账",
                                        summary = "命中置信度 ≥ 85% 时静默入账，低置信度从底部弹出确认卡片",
                                        checked = silentAutoRecord,
                                        onCheckedChange = { appPrefs.setSilentAutoRecord(it) }
                                    )
                                    SuperSwitch(
                                        title = "底部悬浮窗不透明模式",
                                        summary = "开启后悬浮窗为纯色高对比度背景，关闭后恢复半透明毛玻璃",
                                        checked = overlayOpaque,
                                        onCheckedChange = { appPrefs.setOverlayOpaque(it) }
                                    )
                                    SuperArrow(
                                        title = "悬浮窗权限",
                                        summary = if (canOverlay) "已授予" else "未授予，点击前往开启",
                                        onClick = {
                                            val intent = Intent(
                                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                Uri.parse("package:${context.packageName}")
                                            )
                                            context.startActivity(intent)
                                        }
                                    )
                                    SuperArrow(
                                        title = "自定义分类与图标管理",
                                        summary = "共 ${categories.size} 个分类，支持增删改与自定义矢量图标",
                                        onClick = { showCategoryManager = true }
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
                                    onSaveWebDavConfig = { url, user, pass, encPass ->
                                        appPrefs.saveWebDavConfig(url, user, pass, encPass)
                                    }
                                )
                            }
                        }
                    }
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
private fun HeroSummaryCard(
    monthExpenseCents: Long,
    monthIncomeCents: Long,
    xposedActive: Boolean,
    txCount: Int
) {
    val statusColor = if (xposedActive) Color(0xFF4A9378) else Color(0xFFC6955A)
    GlassCard(modifier = Modifier.fillMaxWidth()) {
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
                fontWeight = FontWeight.Bold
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
                        color = Color(0xFF4A9378)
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
        MiuixTheme.colorScheme.onSurface
    } else {
        Color(0xFF4A9378)
    }

    GlassCard(modifier = Modifier.fillMaxWidth()) {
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
