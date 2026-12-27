package com.lspledger.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lspledger.app.data.CategoryEntity
import com.lspledger.app.data.RecordType
import com.lspledger.app.data.TransactionItem
import com.lspledger.app.data.formatCents
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToLong

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddRecordOverlay(
    visible: Boolean,
    categories: List<CategoryEntity>,
    initialItem: TransactionItem? = null,
    sessionKey: Int = 0,
    onDismiss: () -> Unit,
    onSave: (type: RecordType, amountCents: Long, categoryId: Long, tags: List<String>, note: String) -> Unit
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing)),
        exit = fadeOut(animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing))
    ) {
        var typeIndex by remember(initialItem, sessionKey) {
            mutableIntStateOf(if (initialItem?.type == RecordType.INCOME) 1 else 0)
        }
        val currentType = if (typeIndex == 0) RecordType.EXPENSE else RecordType.INCOME
        val filteredCategories = remember(categories, currentType) {
            categories.filter { it.type == currentType }
        }
        var selectedCategoryId by remember(currentType, filteredCategories, initialItem, sessionKey) {
            val initialMatch = initialItem?.takeIf { it.type == currentType }?.categoryId
            val validInitial = filteredCategories.firstOrNull { it.id == initialMatch }?.id
            mutableLongStateOf(validInitial ?: filteredCategories.firstOrNull()?.id ?: 0L)
        }
        var amountText by remember(initialItem, sessionKey) {
            mutableStateOf(if (initialItem != null) formatCents(initialItem.amountCents) else "")
        }
        var noteText by remember(initialItem, sessionKey) {
            mutableStateOf(initialItem?.note ?: "")
        }
        var tagsText by remember(initialItem, sessionKey) {
            mutableStateOf(initialItem?.tags?.joinToString(", ") ?: "")
        }
        var errorMsg by remember(sessionKey) { mutableStateOf<String?>(null) }

        val quickTags = remember { listOf("日常", "加班", "聚餐", "网购", "报销") }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                ),
            contentAlignment = Alignment.BottomCenter
        ) {
            OpaqueBottomSheetSurface(
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .animateEnterExit(
                        enter = slideInVertically(
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow
                            ),
                            initialOffsetY = { it }
                        ),
                        exit = slideOutVertically(
                            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                            targetOffsetY = { it }
                        )
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateContentSize(
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow
                            )
                        )
                        .verticalScroll(rememberScrollState())
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        GlassSheetHandle()
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (initialItem == null) "记一笔" else "编辑账单",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "取消",
                            fontSize = 14.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier
                                .clickable(onClick = onDismiss)
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }

                    MiuixSegmentedSwitch(
                        options = listOf("支出", "收入"),
                        selectedIndex = typeIndex,
                        onSelect = { typeIndex = it }
                    )

                    TextField(
                        value = amountText,
                        onValueChange = { input ->
                            if (input.isEmpty() || input.matches(Regex("^\\d{0,9}(\\.\\d{0,2})?$"))) {
                                amountText = input
                                errorMsg = null
                            }
                        },
                        label = "金额（元）",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Text(
                        text = "选择分类",
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        filteredCategories.forEach { cat ->
                            val selected = cat.id == selectedCategoryId
                            val catColor = parseHexColor(cat.colorHex)
                            val chipBg by animateColorAsState(
                                targetValue = if (selected) catColor.copy(alpha = 0.16f) else MiuixTheme.colorScheme.surfaceVariant,
                                animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                                label = "cat_bg_${cat.id}"
                            )
                            val chipBorder by animateColorAsState(
                                targetValue = if (selected) catColor else Color.Transparent,
                                animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                                label = "cat_border_${cat.id}"
                            )
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(chipBg)
                                    .border(
                                        width = 1.5.dp,
                                        color = chipBorder,
                                        shape = RoundedCornerShape(12.dp)
                                    )
                                    .clickable { selectedCategoryId = cat.id }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = CategoryIcons.resolve(cat.iconKey, cat.name),
                                    contentDescription = cat.name,
                                    tint = catColor,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = cat.name,
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                )
                            }
                        }
                    }

                    TextField(
                        value = noteText,
                        onValueChange = { noteText = it },
                        label = "备注 / 商户名（可选）",
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    TextField(
                        value = tagsText,
                        onValueChange = { tagsText = it },
                        label = "标签（多个用逗号隔开，可选）",
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        quickTags.forEach { tag ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MiuixTheme.colorScheme.surfaceVariant)
                                    .clickable {
                                        val existing = tagsText.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                                        if (tag !in existing) {
                                            tagsText = (existing + tag).joinToString(", ")
                                        }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = "+ $tag",
                                    fontSize = 12.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = errorMsg != null,
                        enter = expandVertically(
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow
                            )
                        ) + fadeIn(tween(180, easing = FastOutSlowInEasing)),
                        exit = shrinkVertically(
                            animationSpec = tween(160, easing = FastOutSlowInEasing)
                        ) + fadeOut(tween(140, easing = FastOutSlowInEasing))
                    ) {
                        Text(
                            text = errorMsg.orEmpty(),
                            fontSize = 12.sp,
                            color = Color(0xFFE53935)
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Button(
                        onClick = {
                            val yuan = amountText.toDoubleOrNull()
                            if (yuan == null || yuan <= 0.0) {
                                errorMsg = "请输入大于 0 的有效金额"
                                return@Button
                            }
                            if (selectedCategoryId <= 0L) {
                                errorMsg = "请选择一个分类"
                                return@Button
                            }
                            val cents = (yuan * 100.0).roundToLong()
                            val tags = tagsText.split(",", "，").map { it.trim() }.filter { it.isNotEmpty() }
                            onSave(currentType, cents, selectedCategoryId, tags, noteText)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (currentType == RecordType.EXPENSE) "确认支出" else "确认收入",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}
