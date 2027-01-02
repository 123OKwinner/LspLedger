package com.lspledger.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private val hexColorCache = java.util.concurrent.ConcurrentHashMap<String, Color>()
private val shortTimeFormat = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
}

fun parseHexColor(hex: String, fallback: Color = Color(0xFF4D96FF)): Color {
    return hexColorCache.getOrPut(hex) {
        try {
            Color(android.graphics.Color.parseColor(hex))
        } catch (_: Throwable) {
            fallback
        }
    }
}

fun formatTimeShort(epochMs: Long): String {
    return shortTimeFormat.get()?.format(Date(epochMs)) ?: ""
}

/**
 * Pure HyperOS / Miuix opaque bottom-docked sheet surface.
 */
@Composable
fun OpaqueBottomSheetSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .clip(shape)
            .background(MiuixTheme.colorScheme.surfaceContainer),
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
            .background(if (isDark) Color.White.copy(alpha = 0.24f) else Color.Black.copy(alpha = 0.14f))
    )
}

/**
 * Liquid Glass Q-bouncy segmented switch shared across all tabs & sheets:
 * - Translucent glass track with top-lit specular rim
 * - Bouncy spring sliding liquid droplet with velocity-coupled squash & stretch
 * - Subtle text pop + crisp haptic tick on selection
 */
@Composable
fun MiuixSegmentedSwitch(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color = MiuixTheme.colorScheme.primary
) {
    if (options.isEmpty()) return
    val isDark = isSystemInDarkTheme()
    val haptic = LocalHapticFeedback.current
    val safeIndex = selectedIndex.coerceIn(0, options.lastIndex)

    val animatedPos by animateFloatAsState(
        targetValue = safeIndex.toFloat(),
        animationSpec = spring(
            dampingRatio = 0.56f,
            stiffness = 360f
        ),
        label = "seg_liquid_pos"
    )
    val motion = abs(animatedPos - safeIndex.toFloat())
    val stretchX = 1f + (motion * 0.14f).coerceAtMost(0.16f)
    val squashY = 1f - (motion * 0.08f).coerceAtMost(0.08f)

    val trackBg = if (isDark) {
        Color.White.copy(alpha = 0.07f)
    } else {
        Color.Black.copy(alpha = 0.05f)
    }
    val trackBorder = if (isDark) {
        Color.White.copy(alpha = 0.12f)
    } else {
        Color.Black.copy(alpha = 0.06f)
    }
    val dropletFill = if (isDark) {
        accentColor.copy(alpha = 0.24f)
    } else {
        Color.White
    }
    val dropletBorder = if (isDark) {
        accentColor.copy(alpha = 0.36f)
    } else {
        accentColor.copy(alpha = 0.22f)
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(trackBg)
            .border(width = 0.8.dp, color = trackBorder, shape = RoundedCornerShape(999.dp))
            .padding(4.dp)
    ) {
        val segmentWidth = maxWidth / options.size

        // Q-bouncy solid-glass sliding droplet (no gradient fill)
        Box(
            modifier = Modifier
                .offset(x = segmentWidth * animatedPos)
                .width(segmentWidth)
                .fillMaxHeight()
                .graphicsLayer {
                    scaleX = stretchX
                    scaleY = squashY
                }
                .shadow(
                    elevation = if (isDark) 3.dp else 5.dp,
                    shape = RoundedCornerShape(999.dp),
                    ambientColor = Color.Black.copy(alpha = 0.08f),
                    spotColor = Color.Black.copy(alpha = 0.12f)
                )
                .clip(RoundedCornerShape(999.dp))
                .background(dropletFill)
                .border(width = 0.8.dp, color = dropletBorder, shape = RoundedCornerShape(999.dp))
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
        ) {
            options.forEachIndexed { index, label ->
                val selected = index == safeIndex
                val textColor by animateColorAsState(
                    targetValue = if (selected) {
                        accentColor
                    } else {
                        MiuixTheme.colorScheme.onSurfaceVariantSummary
                    },
                    animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
                    label = "seg_text_$index"
                )
                val textScale by animateFloatAsState(
                    targetValue = if (selected) 1.04f else 0.98f,
                    animationSpec = spring(
                        dampingRatio = 0.48f,
                        stiffness = 420f
                    ),
                    label = "seg_scale_$index"
                )
                val maxLabelLen = remember(options) { options.maxOfOrNull { it.length } ?: 0 }
                val segFontSize = when {
                    options.size >= 4 -> 12.sp
                    maxLabelLen >= 8 -> 12.sp
                    options.size == 3 || maxLabelLen >= 6 -> 13.sp
                    else -> 14.sp
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            if (!selected) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            onSelect(index)
                        }
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        fontSize = segFontSize,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = textColor,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.graphicsLayer {
                            scaleX = textScale
                            scaleY = textScale
                        }
                    )
                }
            }
        }
    }
}

/**
 * Unified Liquid Glass pill / chip / badge / action button matching the floating nav bar & segmented switches:
 * - Rounded 999.dp capsule with translucent glass sheen & top-lit specular rim
 * - Optional Q-bouncy selection scale + subtle haptic feedback when clickable
 */
@Composable
fun LiquidGlassPill(
    modifier: Modifier = Modifier,
    accentColor: Color = MiuixTheme.colorScheme.primary,
    selected: Boolean = false,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val haptic = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        targetValue = if (selected) 1.03f else 1.0f,
        animationSpec = spring(dampingRatio = 0.50f, stiffness = 420f),
        label = "glass_pill_scale"
    )
    val fillColor = if (selected) {
        accentColor.copy(alpha = if (isDark) 0.22f else 0.14f)
    } else {
        if (isDark) Color.White.copy(alpha = 0.07f) else Color.Black.copy(alpha = 0.045f)
    }
    val borderColor = if (selected) {
        accentColor.copy(alpha = if (isDark) 0.42f else 0.32f)
    } else {
        if (isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.07f)
    }

    val clickMod = if (onClick != null) {
        Modifier.clickable(
            enabled = enabled,
            interactionSource = remember { MutableInteractionSource() },
            indication = null
        ) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        }
    } else {
        Modifier
    }

    Row(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(999.dp))
            .background(fillColor)
            .border(width = if (selected) 1.dp else 0.8.dp, color = borderColor, shape = RoundedCornerShape(999.dp))
            .then(clickMod)
            .padding(contentPadding),
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}
