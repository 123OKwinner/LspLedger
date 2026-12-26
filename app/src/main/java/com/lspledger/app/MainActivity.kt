package com.lspledger.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lspledger.app.engine.LocalKotlinRuleEngine
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme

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
    val tabs = remember { listOf("账单", "统计", "规则 AI", "设置") }
    var selectedTab by remember { mutableIntStateOf(0) }
    val xposedStatus by LspLedgerApp.xposedStatus.collectAsState()
    val ruleEngine = remember { LocalKotlinRuleEngine() }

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
                                Text(
                                    text = "本月支出",
                                    fontSize = 13.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "¥ 0.00",
                                    fontSize = 30.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "本月收入 ¥ 0.00",
                                        fontSize = 13.sp,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                    )
                                    Text(
                                        text = if (xposedStatus.active) "LSPosed 已激活" else "LSPosed 未激活",
                                        fontSize = 13.sp,
                                        color = MiuixTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                    item { SmallTitle(text = "最近账单（骨架预览）") }
                    item {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            BasicComponent(
                                title = "暂无自动采集账单",
                                summary = "在 LSPosed 管理器中启用本模块并勾选微信/支付宝后，消费将自动入账"
                            )
                        }
                    }
                }

                1 -> {
                    item { SmallTitle(text = "分类占比") }
                    item {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            BasicComponent(
                                title = "图表统计模块",
                                summary = "阶段 1 将接入自定义分类/标签与收支趋势图"
                            )
                        }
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
                                summary = "配置 OpenAI 兼容接口后，可针对未匹配账单与手动纠偏记录自动生成本地规则"
                            )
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
                    item { SmallTitle(text = "数据与同步（纯本地离线）") }
                    item {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            BasicComponent(
                                title = "WebDAV 云同步与加密备份",
                                summary = "待配置（阶段 4 实现）"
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
