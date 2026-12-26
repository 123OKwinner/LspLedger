package com.lspledger.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun parseHexColor(hex: String, fallback: Color = Color(0xFF5E89B3)): Color {
    return try {
        Color(android.graphics.Color.parseColor(hex))
    } catch (_: Throwable) {
        fallback
    }
}

fun formatTimeShort(epochMs: Long): String {
    val sdf = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
    return sdf.format(Date(epochMs))
}

/**
 * Painterly HyperOS ambient glass backdrop with ultra-subtle Morandi mist gradients
 * (mist-blue, lavender-pearl, warm-ivory / deep mineral indigo) so frosted cards feel calm and luminous.
 */
@Composable
fun GlassBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val baseBg = if (isDark) Color(0xFF0C0F14) else Color(0xFFF4F5F8)
    val glowTopLeft = if (isDark) Color(0x2A355078) else Color(0x286D8EB8)
    val glowMidRight = if (isDark) Color(0x22493F6E) else Color(0x228F82B8)
    val glowBottom = if (isDark) Color(0x1E33564F) else Color(0x22D6B89C)

    Box(modifier = modifier.fillMaxSize().background(baseBg)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(glowTopLeft, Color.Transparent),
                    center = Offset(size.width * 0.14f, size.height * 0.08f),
                    radius = size.width * 0.90f
                ),
                center = Offset(size.width * 0.14f, size.height * 0.08f),
                radius = size.width * 0.90f
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(glowMidRight, Color.Transparent),
                    center = Offset(size.width * 0.90f, size.height * 0.34f),
                    radius = size.width * 0.82f
                ),
                center = Offset(size.width * 0.90f, size.height * 0.34f),
                radius = size.width * 0.82f
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(glowBottom, Color.Transparent),
                    center = Offset(size.width * 0.24f, size.height * 0.86f),
                    radius = size.width * 0.80f
                ),
                center = Offset(size.width * 0.24f, size.height * 0.86f),
                radius = size.width * 0.80f
            )
        }
        content()
    }
}

/**
 * Translucent HyperOS frosted-glass card with refined specular rim highlight and balanced contrast.
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(20.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val glassFill = if (isDark) Color(0xB3181C24) else Color(0xCCFDFDFE)
    val borderBrush = Brush.verticalGradient(
        colors = if (isDark) {
            listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.04f))
        } else {
            listOf(Color.White.copy(alpha = 0.92f), Color(0xFFCBD4E1).copy(alpha = 0.30f))
        }
    )

    Column(
        modifier = modifier
            .clip(shape)
            .background(glassFill)
            .border(width = 0.75.dp, brush = borderBrush, shape = shape),
        content = content
    )
}

/**
 * Crisp 100% opaque bottom-docked sheet surface for maximum readability of forms & lists.
 */
@Composable
fun OpaqueBottomSheetSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val surfaceColor = if (isDark) Color(0xFF1C1F26) else Color(0xFFFFFFFF)
    val borderColor = if (isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.06f)

    Column(
        modifier = modifier
            .clip(shape)
            .background(surfaceColor)
            .border(width = 0.75.dp, color = borderColor, shape = shape),
        content = content
    )
}

@Composable
fun GlassSheetHandle(modifier: Modifier = Modifier) {
    val isDark = isSystemInDarkTheme()
    Box(
        modifier = modifier
            .width(40.dp)
            .height(4.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(if (isDark) Color.White.copy(alpha = 0.28f) else Color.Black.copy(alpha = 0.18f))
    )
}

@Composable
fun MiuixSegmentedSwitch(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = isSystemInDarkTheme()
    val trackColor = if (isDark) Color(0x661C2029) else Color(0x66FFFFFF)
    val pillColor = if (isDark) Color(0xCC2C3240) else Color(0xEEFFFFFF)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(trackColor)
            .border(
                width = 1.dp,
                color = if (isDark) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.7f),
                shape = RoundedCornerShape(14.dp)
            )
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        options.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            val bgColor by animateColorAsState(
                targetValue = if (selected) pillColor else Color.Transparent,
                animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                label = "seg_bg_$index"
            )
            val textColor by animateColorAsState(
                targetValue = if (selected) {
                    MiuixTheme.colorScheme.primary
                } else {
                    MiuixTheme.colorScheme.onSurfaceVariantSummary
                },
                animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                label = "seg_text_$index"
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(bgColor)
                    .clickable { onSelect(index) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    fontSize = 14.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = textColor
                )
            }
        }
    }
}
