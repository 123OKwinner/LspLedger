package com.lspledger.app

import android.os.Bundle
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
import com.lspledger.app.data.LedgerRepository
import com.lspledger.app.data.RecordType
import com.lspledger.app.data.TransactionItem
import com.lspledger.app.data.formatCents
import com.lspledger.app.engine.LocalKotlinRuleEngine
import com.lspledger.app.ui.AddRecordOverlay
import com.lspledger.app.ui.CategoryManagerOverlay
import com.lspledger.app.ui.StatsSection
import com.lspledger.app.ui.formatTimeShort
import com.lspledger.app.ui.parseHexColor
import kotlinx.coroutines.launch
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
    val scope = rememberCoroutineScope()

    val categories by repository.categories.collectAsState()
    val transactions by repository.transactions.collectAsState()
    val xposedStatus by LspLedgerApp.xposedStatus.collectAsState()
    val ruleEngine = remember { LocalKotlinRuleEngine() }

    LaunchedEffect(Unit) {
        repository.refreshAll()
    }

    val tabs = remember { listOf("账单", "统计", "规则 AI", "设置") }
    var selectedTab by remember { mutableIntStateOf(0) }
    var showAddSheet by remember { mutableStateOf(false) }
    var showCategoryManager by remember { mutableStateOf(false) }
    var testBillInput by remember { mutableStateOf("美团外卖支付 28.50 元") }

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
                                        summary = "点击上方「+ 记一笔」体验手动记账；后续阶段 2 将打通微信/支付宝自动入账"
                                    )
                                }
                            }
                        } else {
                            items(transactions, key = { it.id }) { item ->
                                TransactionRowCard(
                                    item = item,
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
                        item { SmallTitle(text = "本地规则引擎") }
                        item {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                BasicComponent(
                                    title = "当前引擎后端",
                                    summary = ruleEngine.backendName
                                )
                                BasicComponent(
                                    title = "AI 根据习惯生成规则",
                                    summary = "阶段 3 将接入 OpenAI 兼容接口：分析未匹配账单与你的纠偏记录，自动生成本地规则"
                                )
                            }
                        }
                        item { SmallTitle(text = "本地规则沙盒测试") }
                        item {
                            val matchResult = remember(testBillInput) {
                                ruleEngine.evaluateRawBill("SANDBOX", testBillInput)
                            }
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    TextField(
                                        value = testBillInput,
                                        onValueChange = { testBillInput = it },
                                        label = "模拟原始账单文本",
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Text(
                                        text = if (matchResult.matched) {
                                            "命中规则：${matchResult.ruleName} → 分类「${matchResult.category}」"
                                        } else {
                                            "未命中内置规则（阶段 3 将交由 AI 生成新规则）"
                                        },
                                        fontSize = 13.sp,
                                        color = if (matchResult.matched) {
                                            MiuixTheme.colorScheme.primary
                                        } else {
                                            MiuixTheme.colorScheme.onSurfaceVariantSummary
                                        }
                                    )
                                }
                            }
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
                                        "默认推荐：微信 (com.tencent.mm)、支付宝 (com.eg.android.AlipayGphone)"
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
                        item { SmallTitle(text = "数据与同步（纯本地离线）") }
                        item {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                BasicComponent(
                                    title = "WebDAV 云同步与加密备份",
                                    summary = "阶段 4 实现"
                                )
                                BasicComponent(
                                    title = "历史账单导入导出",
                                    summary = "支持微信/支付宝 CSV、钱迹迁移（阶段 4 实现）"
                                )
                            }
                        }
                    }
                }

                item { Spacer(modifier = Modifier.height(16.dp)) }
            }
        }

        if (showAddSheet) {
            AddRecordOverlay(
                categories = categories,
                onDismiss = { showAddSheet = false },
                onSave = { type, amountCents, categoryId, tags, note ->
                    scope.launch {
                        repository.addTransaction(
                            type = type,
                            amountCents = amountCents,
                            categoryId = categoryId,
                            tags = tags,
                            note = note
                        )
                        showAddSheet = false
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
    onDelete: () -> Unit
) {
    val dotColor = parseHexColor(item.categoryColorHex)
    val amountPrefix = if (item.type == RecordType.EXPENSE) "-" else "+"
    val amountColor = if (item.type == RecordType.EXPENSE) Color(0xFFE53935) else Color(0xFF00A86B)

    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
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
