package com.lspledger.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lspledger.app.data.DailyStat
import com.lspledger.app.data.RecordType
import com.lspledger.app.data.TransactionItem
import com.lspledger.app.data.formatCents
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

@Composable
fun BillsPage(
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
                                Button(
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
                                Button(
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
