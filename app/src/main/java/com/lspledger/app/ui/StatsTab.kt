package com.lspledger.app.ui

import androidx.compose.animation.Crossfade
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
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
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

    val (activeYear, periodLabel, periodItems) = remember(transactions, periodIndex, periodOffset) {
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
            Triple(targetYear, label, transactions.filter { it.occurredAt in start until end })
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
            Triple(targetYear, label, transactions.filter { it.occurredAt in start until end })
        }
    }

    val monthly12Expenses: List<Long> = remember(transactions, activeYear) {
        val buckets = LongArray(12)
        val cal = Calendar.getInstance()
        transactions.forEach { tx ->
            if (tx.type == RecordType.EXPENSE) {
                cal.timeInMillis = tx.occurredAt
                if (cal.get(Calendar.YEAR) == activeYear) {
                    val m = cal.get(Calendar.MONTH)
                    if (m in 0..11) buckets[m] += tx.amountCents
                }
            }
        }
        buckets.toList()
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

        // 3. Donut chart with all category names, percentages & amounts labeled directly on chart
        Card(modifier = Modifier.fillMaxWidth()) {
            Crossfade(
                targetState = Pair(modeIndex, periodLabel),
                animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                label = "stats_donut_crossfade"
            ) { _ ->
                if (activeStats.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(252.dp)
                            .padding(horizontal = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "${periodLabel}暂无${currentType.label}数据",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "切换其他月份/年份，或在「账单」页添加记录后这里会自动统计",
                                fontSize = 12.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        val labelTextColor = MiuixTheme.colorScheme.onSurface.toArgb()
                        val subTextColor = MiuixTheme.colorScheme.onSurfaceVariantSummary.toArgb()
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(252.dp)
                        ) {
                            Canvas(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(252.dp)
                            ) {
                                val strokeWidth = 20.dp.toPx()
                                val outerRadius = 64.dp.toPx()
                                val arcRadius = outerRadius - strokeWidth / 2f
                                val diameter = arcRadius * 2f
                                val cx = size.width / 2f
                                val cy = size.height / 2f
                                val topLeft = Offset(cx - arcRadius, cy - arcRadius)

                                data class SliceLabel(
                                    val name: String,
                                    val pct: Int,
                                    val amountCents: Long,
                                    val color: Color,
                                    val cosA: Float,
                                    val sinA: Float,
                                    var y: Float
                                )

                                val rightLabels = mutableListOf<SliceLabel>()
                                val leftLabels = mutableListOf<SliceLabel>()

                                var startAngle = -90f
                                activeStats.forEach { stat ->
                                    val sliceColor = parseHexColor(stat.colorHex)
                                    val sweep = max(stat.ratio * 360f, 2f)
                                    drawArc(
                                        color = sliceColor,
                                        startAngle = startAngle,
                                        sweepAngle = sweep,
                                        useCenter = false,
                                        topLeft = topLeft,
                                        size = Size(diameter, diameter),
                                        style = Stroke(width = strokeWidth, cap = StrokeCap.Butt)
                                    )
                                    val midRad = Math.toRadians((startAngle + sweep / 2f).toDouble())
                                    val cosA = cos(midRad).toFloat()
                                    val sinA = sin(midRad).toFloat()
                                    val pct = (stat.ratio * 100f).roundToInt().coerceAtLeast(1)
                                    val entry = SliceLabel(
                                        name = stat.categoryName,
                                        pct = pct,
                                        amountCents = stat.totalCents,
                                        color = sliceColor,
                                        cosA = cosA,
                                        sinA = sinA,
                                        y = cy + sinA * (outerRadius + 14.dp.toPx())
                                    )
                                    if (cosA >= 0f) rightLabels += entry else leftLabels += entry
                                    startAngle += sweep
                                }

                                val minGap = 28.dp.toPx()
                                val topBound = 18.dp.toPx()
                                val bottomBound = size.height - 18.dp.toPx()

                                fun relaxLabels(list: MutableList<SliceLabel>) {
                                    list.sortBy { it.y }
                                    for (i in 1 until list.size) {
                                        if (list[i].y - list[i - 1].y < minGap) {
                                            list[i].y = list[i - 1].y + minGap
                                        }
                                    }
                                    if (list.isNotEmpty() && list.last().y > bottomBound) {
                                        val shift = list.last().y - bottomBound
                                        list.forEach { it.y -= shift }
                                    }
                                    for (i in list.size - 2 downTo 0) {
                                        if (list[i + 1].y - list[i].y < minGap) {
                                            list[i].y = list[i + 1].y - minGap
                                        }
                                    }
                                    list.forEach { it.y = it.y.coerceIn(topBound, bottomBound) }
                                }

                                relaxLabels(rightLabels)
                                relaxLabels(leftLabels)

                                val titlePaint = android.graphics.Paint().apply {
                                    isAntiAlias = true
                                    color = labelTextColor
                                    textSize = 11.sp.toPx()
                                    isFakeBoldText = true
                                }
                                val amtPaint = android.graphics.Paint().apply {
                                    isAntiAlias = true
                                    color = subTextColor
                                    textSize = 9.5.sp.toPx()
                                }
                                val lineStroke = 1.2.dp.toPx()
                                val dotRadius = 2.4.dp.toPx()
                                val elbowR = outerRadius + 10.dp.toPx()
                                val tickLen = 9.dp.toPx()

                                fun drawSide(list: List<SliceLabel>, isRight: Boolean) {
                                    val align = if (isRight) {
                                        android.graphics.Paint.Align.LEFT
                                    } else {
                                        android.graphics.Paint.Align.RIGHT
                                    }
                                    titlePaint.textAlign = align
                                    amtPaint.textAlign = align
                                    list.forEach { item ->
                                        val p0 = Offset(
                                            cx + item.cosA * (outerRadius + 3.dp.toPx()),
                                            cy + item.sinA * (outerRadius + 3.dp.toPx())
                                        )
                                        val elbowX = if (isRight) {
                                            max(cx + item.cosA * elbowR, cx + outerRadius + 7.dp.toPx())
                                        } else {
                                            minOf(cx + item.cosA * elbowR, cx - outerRadius - 7.dp.toPx())
                                        }
                                        val p1 = Offset(elbowX, item.y)
                                        val endX = if (isRight) elbowX + tickLen else elbowX - tickLen
                                        val p2 = Offset(endX, item.y)

                                        drawCircle(color = item.color, radius = dotRadius, center = p0)
                                        drawLine(
                                            color = item.color.copy(alpha = 0.78f),
                                            start = p0,
                                            end = p1,
                                            strokeWidth = lineStroke
                                        )
                                        drawLine(
                                            color = item.color.copy(alpha = 0.78f),
                                            start = p1,
                                            end = p2,
                                            strokeWidth = lineStroke
                                        )

                                        val textX = if (isRight) endX + 4.dp.toPx() else endX - 4.dp.toPx()
                                        val shortName = if (item.name.length > 4) item.name.take(4) else item.name
                                        drawContext.canvas.nativeCanvas.drawText(
                                            "$shortName ${item.pct}%",
                                            textX,
                                            item.y - 1.dp.toPx(),
                                            titlePaint
                                        )
                                        drawContext.canvas.nativeCanvas.drawText(
                                            "¥${formatCents(item.amountCents)}",
                                            textX,
                                            item.y + 10.dp.toPx(),
                                            amtPaint
                                        )
                                    }
                                }

                                drawSide(rightLabels, isRight = true)
                                drawSide(leftLabels, isRight = false)
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = "$periodLabel${currentType.label}",
                                    fontSize = 10.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                                Text(
                                    text = "¥${formatCents(totalCents)}",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Yearly 12-month expense breakdown bar chart
        SmallTitle(text = "${activeYear} 年各月支出（1–12 月）")
        YearlyMonthlyExpenseCard(
            year = activeYear,
            monthlyCents = monthly12Expenses
        )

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

@Composable
private fun YearlyMonthlyExpenseCard(
    year: Int,
    monthlyCents: List<Long>
) {
    val currentMonthIdx = remember { Calendar.getInstance().get(Calendar.MONTH) }
    var selectedMonth by remember(year, monthlyCents) {
        val defaultIdx = if (monthlyCents.getOrElse(currentMonthIdx) { 0L } > 0L) {
            currentMonthIdx
        } else {
            monthlyCents.indexOfFirst { it > 0L }.takeIf { it >= 0 } ?: currentMonthIdx
        }
        mutableIntStateOf(defaultIdx)
    }

    val yearTotal = remember(monthlyCents) { monthlyCents.sum() }
    val maxMonth = remember(monthlyCents) { max(monthlyCents.maxOrNull() ?: 0L, 1L) }
    val selectedCents = monthlyCents.getOrElse(selectedMonth) { 0L }
    val barColor = LedgerColors.ExpenseRed

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${year}年合计 ¥${formatCents(yearTotal)}",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "${selectedMonth + 1}月 ¥${formatCents(selectedCents)}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (selectedCents > 0L) barColor else MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(122.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                monthlyCents.forEachIndexed { idx, cents ->
                    val isSelected = idx == selectedMonth
                    val ratio = (cents.toFloat() / maxMonth.toFloat()).coerceIn(0f, 1f)
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Bottom,
                        modifier = Modifier
                            .weight(1f)
                            .clickable { selectedMonth = idx }
                    ) {
                        if (cents > 0L) {
                            Text(
                                text = formatCompactMonthAmount(cents),
                                fontSize = 9.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSelected) barColor else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                maxLines = 1,
                                softWrap = false
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                        }
                        Box(
                            modifier = Modifier
                                .width(12.dp)
                                .height((ratio * 74f).dp.coerceAtLeast(if (cents > 0L) 6.dp else 3.dp))
                                .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                                .background(
                                    when {
                                        cents <= 0L -> MiuixTheme.colorScheme.surfaceVariant
                                        isSelected -> barColor
                                        else -> barColor.copy(alpha = 0.65f)
                                    }
                                )
                        )
                        Spacer(modifier = Modifier.height(5.dp))
                        Text(
                            text = "${idx + 1}月",
                            fontSize = 10.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            color = if (isSelected) barColor else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

private fun formatCompactMonthAmount(cents: Long): String {
    if (cents >= 1_000_000L) {
        return String.format(java.util.Locale.US, "%.1fw", cents / 1_000_000.0)
    }
    if (cents >= 100_000L) {
        return String.format(java.util.Locale.US, "%.1fk", cents / 100_000.0)
    }
    if (cents % 100L == 0L || cents >= 10_000L) {
        return (cents / 100L).toString()
    }
    return formatCents(cents)
}
