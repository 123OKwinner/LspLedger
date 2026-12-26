package com.lspledger.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lspledger.app.data.CategoryStat
import com.lspledger.app.data.DailyStat
import com.lspledger.app.data.RecordType
import com.lspledger.app.data.formatCents
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.max

@Composable
fun StatsSection(
    expenseStats: List<CategoryStat>,
    incomeStats: List<CategoryStat>,
    dailyStats: List<DailyStat>
) {
    var modeIndex by remember { mutableIntStateOf(0) }
    val currentType = if (modeIndex == 0) RecordType.EXPENSE else RecordType.INCOME
    val activeStats = if (modeIndex == 0) expenseStats else incomeStats
    val totalCents = activeStats.sumOf { it.totalCents }

    var chartAnimationReady by remember(modeIndex) { mutableStateOf(false) }
    LaunchedEffect(modeIndex) {
        chartAnimationReady = true
    }
    val donutSweepProgress by animateFloatAsState(
        targetValue = if (chartAnimationReady) 1f else 0f,
        animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing),
        label = "donut_sweep_progress"
    )

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        MiuixSegmentedSwitch(
            options = listOf("支出统计", "收入统计"),
            selectedIndex = modeIndex,
            onSelect = { modeIndex = it }
        )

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
                    title = "暂无${currentType.label}数据",
                    summary = "在「账单」页点击「+ 记一笔」添加记录后，这里会自动生成分类环形图与排行"
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(168.dp)) {
                        Canvas(modifier = Modifier.size(168.dp)) {
                            val strokeWidth = 26.dp.toPx()
                            val diameter = size.minDimension - strokeWidth
                            val topLeft = Offset(strokeWidth / 2f, strokeWidth / 2f)
                            var startAngle = -90f
                            activeStats.forEach { stat ->
                                val sweep = max(stat.ratio * 360f, 2f) * donutSweepProgress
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
                                text = "总${currentType.label}",
                                fontSize = 12.sp,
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
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        activeStats.forEach { stat ->
                            val color = parseHexColor(stat.colorHex)
                            val pct = (stat.ratio * 100f).toInt()
                            val animatedBarFraction = (stat.ratio * donutSweepProgress).coerceIn(0.03f, 1f)
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            modifier = Modifier
                                                .size(10.dp)
                                                .clip(CircleShape)
                                                .background(color)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "${stat.categoryName} (${stat.count}笔)",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                    Text(
                                        text = "¥${formatCents(stat.totalCents)} · $pct%",
                                        fontSize = 13.sp,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(MiuixTheme.colorScheme.surfaceVariant)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(animatedBarFraction)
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

        SmallTitle(text = "近 7 天${currentType.label}趋势")

        Card(modifier = Modifier.fillMaxWidth()) {
            val values = dailyStats.map {
                if (currentType == RecordType.EXPENSE) it.expenseCents else it.incomeCents
            }
            val maxVal = max(values.maxOrNull() ?: 0L, 1L)
            val targetBarColor = if (currentType == RecordType.EXPENSE) Color(0xFFFF6B6B) else Color(0xFF00B894)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(110.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.Bottom
                ) {
                    dailyStats.forEachIndexed { idx, day ->
                        val v = values[idx]
                        val targetRatio = (v.toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
                        val animatedRatio by animateFloatAsState(
                            targetValue = targetRatio,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow
                            ),
                            label = "daily_bar_ratio_$idx"
                        )
                        val animatedBarColor by animateColorAsState(
                            targetValue = if (v > 0) targetBarColor else MiuixTheme.colorScheme.surfaceVariant,
                            animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
                            label = "daily_bar_color_$idx"
                        )
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Bottom,
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(16.dp)
                                    .height((animatedRatio * 76f).dp.coerceAtLeast(if (v > 0) 6.dp else 2.dp))
                                    .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                                    .background(animatedBarColor)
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
}
