package com.lspledger.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.lspledger.app.ipc.BillIngestProvider
import com.lspledger.app.ui.AddRecordOverlay
import com.lspledger.app.ui.CategoryManagerOverlay
import com.lspledger.app.ui.DataSyncSection
import com.lspledger.app.ui.RulesAiSection
import com.lspledger.app.ui.StatsSection
import com.lspledger.app.ui.formatTimeShort
import com.lspledger.app.ui.parseHexColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Calendar

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MiuixTheme {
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
    val aiConfig by appPrefs.aiConfig.collectAsState()
    val webDavConfig by appPrefs.webDavConfig.collectAsState()
    val xposedStatus by LspLedgerApp.xposedStatus.collectAsState()
    val ruleEngine = remember { LocalKotlinRuleEngine() }

    LaunchedEffect(Unit) {
        repository.refreshAll()
        LedgerEventBus.changes.collect {
            repository.refreshAll()
        }
    }

    val tabs = remember { listOf("账单", "统计", "规则 AI", "设置") }
    var selectedTab by remember { mutableIntStateOf(0) }
    var showAddSheet by remember { mutableStateOf(false) }
    var editingItem by remember { mutableStateOf<TransactionItem?>(null) }
    var showCategoryManager by remember { mutableStateOf(false) }

    val monthBounds = remember {
        val cal = Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        cal.timeInMillis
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

    val expenseStats = remember(transactions) {
        repository.computeCategoryStats(transactions, RecordType.EXPENSE)
    }
    val incomeStats = remember(transactions) {
        repository.computeCategoryStats(transactions, RecordType.INCOME)
    }
    val dailyStats = remember(transactions) {
        repository.computeLast7DaysStats(transactions)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = when (selectedTab) {
                        0 -> "LspLedger"
                        1 -> "收支统计"
                        2 -> "规则与 AI"
                        else -> "设置"
                    }
                )
            },
            bottomBar = {
                MiuixSimpleBottomBar(
                    tabs = tabs,
                    selectedIndex = selectedTab,
                    onSelect = { selectedTab = it }
                )
            }
        ) { innerPadding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item { Spacer(modifier = Modifier.height(4.dp)) }

                when (selectedTab) {
                    0 -> {
                        item {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "本月支出",
                                            fontSize = 13.sp,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                        )
                                        Text(
                                            text = if (xposedStatus.active) "LSPosed 已激活" else "LSPosed 未激活",
                                            fontSize = 12.sp,
                                            color = MiuixTheme.colorScheme.primary
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "¥ ${formatCents(monthExpenseCents)}",
                                        fontSize = 30.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "本月收入 ¥ ${formatCents(monthIncomeCents)}",
                                            fontSize = 13.sp,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                        )
                                        Text(
                                            text = "结余 ¥ ${formatCents(monthIncomeCents - monthExpenseCents)}",
                                            fontSize = 13.sp,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(14.dp))
                                    Button(
                                        onClick = { showAddSheet = true },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = "+ 记一笔",
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                        }

                        item { SmallTitle(text = "账单明细 (${transactions.size})") }

                        if (transactions.isEmpty()) {
                            item {
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    BasicComponent(
                                        title = "还没有账单记录",
                                        summary = "点击上方「+ 记一笔」手动记账，或到「规则 AI」页测试自动入账链路"
                                    )
                                }
                            }
                        } else {
                            items(transactions, key = { it.id }) { item ->
                                TransactionRowCard(
                                    item = item,
                                    onEdit = { editingItem = item },
                                    onDelete = {
                                        scope.launch { repository.deleteTransaction(item.id) }
                                    }
                                )
                            }
                        }
                    }

                    1 -> {
                        item {
                            StatsSection(
                                expenseStats = expenseStats,
                                incomeStats = incomeStats,
                                dailyStats = dailyStats
                            )
                        }
                    }

                    2 -> {
                        item {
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
                        item { SmallTitle(text = "LSPosed 模块状态") }
                        item {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                BasicComponent(
                                    title = "框架状态",
                                    summary = if (xposedStatus.active) {
                                        "${xposedStatus.frameworkName} ${xposedStatus.frameworkVersion} · API ${xposedStatus.apiVersion}"
                                    } else {
                                        "未检测到激活状态（请在 LSPosed 管理器中启用模块）"
                                    }
                                )
                                BasicComponent(
                                    title = "已生效作用域",
                                    summary = if (xposedStatus.active) {
                                        "已勾选 ${xposedStatus.scopeCount} 个目标应用"
                                    } else {
                                        "默认推荐：微信、支付宝、云闪付"
                                    }
                                )
                            }
                        }
                        item { SmallTitle(text = "自动入账与悬浮窗") }
                        item {
                            val canOverlay = Settings.canDrawOverlays(context)
                            Card(modifier = Modifier.fillMaxWidth()) {
                                BasicComponent(
                                    title = "高置信度静默自动入账",
                                    summary = if (silentAutoRecord) {
                                        "已开启（置信度 ≥ 85% 自动记账，低置信度弹悬浮窗确认）· 点击切换"
                                    } else {
                                        "已关闭（所有捕获账单都优先弹出悬浮窗由你确认）· 点击切换"
                                    },
                                    onClick = { appPrefs.setSilentAutoRecord(!silentAutoRecord) }
                                )
                                BasicComponent(
                                    title = "悬浮窗权限（快捷确认卡片）",
                                    summary = if (canOverlay) "已授予，可正常弹出快捷确认卡片" else "未授予，点击前往系统设置开启",
                                    onClick = {
                                        val intent = Intent(
                                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                        context.startActivity(intent)
                                    }
                                )
                            }
                        }
                        item { SmallTitle(text = "账本配置") }
                        item {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                BasicComponent(
                                    title = "自定义分类管理",
                                    summary = "当前共 ${categories.size} 个分类，点击新增或管理",
                                    onClick = { showCategoryManager = true }
                                )
                            }
                        }
                        item {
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

                item { Spacer(modifier = Modifier.height(16.dp)) }
            }
        }

        if (showAddSheet || editingItem != null) {
            val targetEdit = editingItem
            AddRecordOverlay(
                categories = categories,
                initialItem = targetEdit,
                onDismiss = {
                    showAddSheet = false
                    editingItem = null
                },
                onSave = { type, amountCents, categoryId, tags, note ->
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
        }

        if (showCategoryManager) {
            CategoryManagerOverlay(
                categories = categories,
                onDismiss = { showCategoryManager = false },
                onAddCategory = { name, type, colorHex ->
                    scope.launch { repository.addCategory(name, type, colorHex) }
                },
                onDeleteCategory = { id ->
                    scope.launch { repository.deleteCategory(id) }
                }
            )
        }
    }
}

@Composable
private fun TransactionRowCard(
    item: TransactionItem,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val dotColor = parseHexColor(item.categoryColorHex)
    val amountPrefix = if (item.type == RecordType.EXPENSE) "-" else "+"
    val amountColor = if (item.type == RecordType.EXPENSE) Color(0xFFE53935) else Color(0xFF00A86B)

    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onEdit)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = item.categoryName,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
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
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                }
            }

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "$amountPrefix¥${formatCents(item.amountCents)}",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = amountColor
                )
                Text(
                    text = "删除",
                    fontSize = 11.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier
                        .clickable(onClick = onDelete)
                        .padding(top = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun MiuixSimpleBottomBar(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MiuixTheme.colorScheme.surface)
            .navigationBarsPadding()
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        tabs.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            Column(
                modifier = Modifier
                    .clickable { onSelect(index) }
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = label,
                    fontSize = 14.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) {
                        MiuixTheme.colorScheme.primary
                    } else {
                        MiuixTheme.colorScheme.onSurfaceVariantSummary
                    }
                )
            }
        }
    }
}
