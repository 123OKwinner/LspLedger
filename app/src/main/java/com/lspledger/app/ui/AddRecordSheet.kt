package com.lspledger.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToLong

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddRecordOverlay(
    categories: List<CategoryEntity>,
    initialItem: TransactionItem? = null,
    onDismiss: () -> Unit,
    onSave: (type: RecordType, amountCents: Long, categoryId: Long, tags: List<String>, note: String) -> Unit
) {
    var typeIndex by remember(initialItem) {
        mutableIntStateOf(if (initialItem?.type == RecordType.INCOME) 1 else 0)
    }
    val currentType = if (typeIndex == 0) RecordType.EXPENSE else RecordType.INCOME
    val filteredCategories = remember(categories, currentType) {
        categories.filter { it.type == currentType }
    }
    var selectedCategoryId by remember(currentType, filteredCategories, initialItem) {
        val initialMatch = initialItem?.takeIf { it.type == currentType }?.categoryId
        val validInitial = filteredCategories.firstOrNull { it.id == initialMatch }?.id
        mutableLongStateOf(validInitial ?: filteredCategories.firstOrNull()?.id ?: 0L)
    }
    var amountText by remember(initialItem) {
        mutableStateOf(if (initialItem != null) formatCents(initialItem.amountCents) else "")
    }
    var noteText by remember(initialItem) {
        mutableStateOf(initialItem?.note ?: "")
    }
    var tagsText by remember(initialItem) {
        mutableStateOf(initialItem?.tags?.joinToString(", ") ?: "")
    }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val quickTags = remember { listOf("日常", "加班", "聚餐", "网购", "报销") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = false) {}
                .navigationBarsPadding()
                .imePadding()
                .padding(12.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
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
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (selected) catColor.copy(alpha = 0.16f)
                                    else MiuixTheme.colorScheme.surfaceVariant
                                )
                                .border(
                                    width = if (selected) 1.5.dp else 0.dp,
                                    color = if (selected) catColor else Color.Transparent,
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .clickable { selectedCategoryId = cat.id }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(catColor)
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
                                .clip(RoundedCornerShape(8.dp))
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

                if (errorMsg != null) {
                    Text(
                        text = errorMsg!!,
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
                        text = "保存账单",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}
