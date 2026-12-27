package com.lspledger.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lspledger.app.data.CategoryStat
import com.lspledger.app.data.DailyStat
import com.lspledger.app.data.LedgerRepository
import com.lspledger.app.data.RecordType
import com.lspledger.app.data.TransactionItem
import com.lspledger.app.data.formatCents
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Calendar
import kotlin.math.max

@Composable
fun StatsSection(
    repository: LedgerRepository,
    transactions: List<TransactionItem>,
    daily7Stats: List<DailyStat>,
    daily30Stats: List<DailyStat>
) {
    var modeIndex by remember { mutableIntStateOf(0) } // 0=支出, 1=收入
    var periodIndex by remember { mutableIntStateOf(0) } // 0=按月, 1=按年
    var periodOffset by remember { mutableIntStateOf(0) } // 0=本月/今年, -1=上月/去年...

    val currentType = if (modeIndex == 0) RecordType.EXPENSE else RecordType.INCOME

    val (periodLabel, periodItems) = remember(transactions, periodIndex, periodOffset) {
        val cal = Calendar.getInstance()
        if (periodIndex == 0) {
            cal.add(Calendar.MONTH, periodOffset)
            val targetYear = cal.get(Calendar.YEAR)
            val targetMonth = cal.get(Calendar.MONTH)
            val start = Calendar.getInstance().apply {
                set(targetYear, targetMonth, 1, 0, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val end = Calendar.getInstance().apply {
                set(targetYear, targetMonth, 1, 0, 0, 0)
                set(Calendar.MILLISECOND, 0)
                add(Calendar.MONTH, 1)
            }.timeInMillis
            val label = "${targetYear}年${targetMonth + 1}月"
            label to transactions.filter { it.occurredAt in start until end }
        } else {
            cal.add(Calendar.YEAR, periodOffset)
            val targetYear = cal.get(Calendar.YEAR)
            val start = Calendar.getInstance().apply {
                set(targetYear, Calendar.JANUARY, 1, 0, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val end = Calendar.getInstance().apply {
                set(targetYear + 1, Calendar.JANUARY, 1, 0, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val label = "${targetYear}年"
            label to transactions.filter { it.occurredAt in start until end }
        }
    }

    val activeStats: List<CategoryStat> = remember(periodItems, currentType) {
        repository.computeCategoryStats(periodItems, currentType)
    }
    val totalCents = remember(activeStats) { activeStats.sumOf { it.totalCents } }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 1. Expense / Income switcher
        MiuixSegmentedSwitch(
            options = listOf("支出统计", "收入统计"),
            selectedIndex = modeIndex,
            onSelect = { modeIndex = it }
        )

        // 2. Month / Year switcher + Period stepper
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MiuixSegmentedSwitch(
                options = listOf("按月", "按年"),
                selectedIndex = periodIndex,
                onSelect = {
                    periodIndex = it
                    periodOffset = 0
                },
                modifier = Modifier.weight(1f)
            )
            Card(
                modifier = Modifier.weight(1.2f)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "‹",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier
                            .clickable { periodOffset -= 1 }
                            .padding(horizontal = 8.dp)
                    )
                    Text(
                        text = periodLabel,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "›",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (periodOffset < 0) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.35f),
                        modifier = Modifier
                            .clickable(enabled = periodOffset < 0) { periodOffset += 1 }
                            .padding(horizontal = 8.dp)
                    )
                }
            }
        }

        // 3. Donut chart + Category ranking with crisp vector icons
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
            if (activeStats.isEmpty()) {
                BasicComponent(
                    title = "${periodLabel}暂无${currentType.label}数据",
                    summary = "切换其他月份/年份，或在「账单」页添加记录后这里会自动统计"
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(164.dp)) {
                        Canvas(modifier = Modifier.size(164.dp)) {
                            val strokeWidth = 24.dp.toPx()
                            val diameter = size.minDimension - strokeWidth
                            val topLeft = Offset(strokeWidth / 2f, strokeWidth / 2f)
                            var startAngle = -90f
                            activeStats.forEach { stat ->
                                val sweep = max(stat.ratio * 360f, 2f)
                                drawArc(
                                    color = parseHexColor(stat.colorHex),
                                    startAngle = startAngle,
                                    sweepAngle = sweep,
                                    useCenter = false,
                                    topLeft = topLeft,
                                    size = Size(diameter, diameter),
                                    style = Stroke(width = strokeWidth, cap = StrokeCap.Butt)
                                )
                                startAngle += sweep
                            }
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = "$periodLabel${currentType.label}",
                                fontSize = 11.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                            Text(
                                text = "¥${formatCents(totalCents)}",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        activeStats.forEach { stat ->
                            val color = parseHexColor(stat.colorHex)
                            val pct = (stat.ratio * 100f).toInt()
                            val barFill by animateFloatAsState(
                                targetValue = stat.ratio.coerceIn(0.03f, 1f),
                                animationSpec = tween(320, easing = FastOutSlowInEasing),
                                label = "catBar"
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = CategoryIcons.resolve(stat.iconKey, stat.categoryName),
                                    contentDescription = stat.categoryName,
                                    tint = color,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = stat.categoryName,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                        Text(
                                            text = "¥${formatCents(stat.totalCents)} · $pct%",
                                            fontSize = 13.sp,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(5.dp))
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(6.dp)
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(MiuixTheme.colorScheme.surfaceVariant)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(barFill)
                                                .height(6.dp)
                                                .clip(RoundedCornerShape(3.dp))
                                                .background(color)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Last 7 days expense trend
        SmallTitle(text = "近 7 天支出趋势")
        WeeklyExpenseTrendCard(daily7Stats = daily7Stats)

        // 5. Last 30 days (1 month) expense trend
        SmallTitle(text = "近 1 个月支出趋势（30 天）")
        Card(modifier = Modifier.fillMaxWidth()) {
            val values30 = daily30Stats.map { it.expenseCents }
            val sum30 = values30.sum()
            val max30 = max(values30.maxOrNull() ?: 0L, 1L)
            val lineColor = LedgerColors.ExpenseRed

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "近 30 天合计 ¥${formatCents(sum30)}",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "峰值 ¥${formatCents(values30.maxOrNull() ?: 0L)}",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(104.dp)
                        .drawWithCache {
                            val linePath = Path()
                            val fillPath = Path()
                            val gradient = Brush.verticalGradient(
                                colors = listOf(
                                    lineColor.copy(alpha = 0.22f),
                                    lineColor.copy(alpha = 0.04f),
                                    Color.Transparent
                                )
                            )
                            val strokeStyle = Stroke(
                                width = 2.5.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round
                            )
                            if (values30.size >= 2) {
                                val stepX = size.width / (values30.size - 1).toFloat()
                                val usableHeight = size.height - 12.dp.toPx()
                                val bottomInset = 6.dp.toPx()
                                values30.forEachIndexed { idx, v ->
                                    val x = idx * stepX
                                    val y = size.height - bottomInset - (v.toFloat() / max30.toFloat()) * usableHeight
                                    if (idx == 0) {
                                        linePath.moveTo(x, y)
                                        fillPath.moveTo(x, size.height)
                                        fillPath.lineTo(x, y)
                                    } else {
                                        linePath.lineTo(x, y)
                                        fillPath.lineTo(x, y)
                                    }
                                }
                                fillPath.lineTo(size.width, size.height)
                                fillPath.close()
                            }
                            onDrawBehind {
                                if (values30.size >= 2) {
                                    drawPath(path = fillPath, brush = gradient)
                                    drawPath(path = linePath, color = lineColor, style = strokeStyle)
                                }
                            }
                        }
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = daily30Stats.firstOrNull()?.dayLabel.orEmpty(),
                        fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                    Text(
                        text = daily30Stats.getOrNull(daily30Stats.size / 2)?.dayLabel.orEmpty(),
                        fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                    Text(
                        text = daily30Stats.lastOrNull()?.dayLabel.orEmpty(),
                        fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                }
            }
        }
    }
}

@Composable
fun WeeklyExpenseTrendCard(
    daily7Stats: List<DailyStat>,
    modifier: Modifier = Modifier
) {
    Card(modifier = modifier.fillMaxWidth()) {
        val values = daily7Stats.map { it.expenseCents }
        val sum7 = values.sum()
        val maxVal = max(values.maxOrNull() ?: 0L, 1L)
        val barColor = LedgerColors.ExpenseRed
        val barBrush = Brush.verticalGradient(
            colors = listOf(barColor, barColor.copy(alpha = 0.78f))
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "近 7 天支出 ¥${formatCents(sum7)}",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "日均 ¥${formatCents(sum7 / 7)}",
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(124.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.Bottom
            ) {
                daily7Stats.forEachIndexed { idx, day ->
                    val v = values[idx]
                    val ratio = (v.toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Bottom,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = formatBarAmount(v),
                            fontSize = 10.sp,
                            fontWeight = if (v > 0) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (v > 0) {
                                barColor
                            } else {
                                MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.5f)
                            },
                            maxLines = 1,
                            softWrap = false
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Box(
                            modifier = Modifier
                                .width(18.dp)
                                .height((ratio * 72f).dp.coerceAtLeast(if (v > 0) 6.dp else 3.dp))
                                .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                                .let { mod ->
                                    if (v > 0) mod.background(barBrush)
                                    else mod.background(MiuixTheme.colorScheme.surfaceVariant)
                                }
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = day.dayLabel,
                            fontSize = 11.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                }
            }
        }
    }
}

private fun formatBarAmount(cents: Long): String {
    if (cents <= 0L) return "0"
    if (cents >= 1_000_000L) {
        return String.format(java.util.Locale.US, "%.1fw", cents / 1_000_000.0)
    }
    if (cents % 100L == 0L || cents >= 100_000L) {
        return (cents / 100L).toString()
    }
    if (cents % 10L == 0L) {
        return "${cents / 100L}.${(cents % 100L) / 10L}"
    }
    return formatCents(cents)
}
