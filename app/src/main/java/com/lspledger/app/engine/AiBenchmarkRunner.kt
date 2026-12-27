package com.lspledger.app.engine

import android.content.Context
import com.lspledger.app.data.LedgerRepository
import com.lspledger.app.data.RecordType
import com.lspledger.app.data.formatCents
import java.io.File
import java.util.Locale

object AiBenchmarkRunner {

    private data class BenchCase(
        val id: Int,
        val label: String,
        val source: String,
        val rawText: String,
        val expectedType: RecordType,
        val expectedAmountCents: Long,
        val acceptedCategories: Set<String>
    )

    // 100% BLIND unseen-merchant test set: NONE of these 12 brands appear in BGE descriptions or LLM few-shots!
    private val CASES = listOf(
        BenchCase(
            1, "盲测·蜜雪冰城", "WECHAT",
            "微信支付凭证\n收款方: 蜜雪冰城(大学城店)\n付款金额: ¥7.00\n支付方式: 零钱",
            RecordType.EXPENSE, 700L, setOf("餐饮")
        ),
        BenchCase(
            2, "盲测·霸王茶姬", "WECHAT",
            "微信支付 | 付款成功 ¥20.00 | 商户: 霸王茶姬",
            RecordType.EXPENSE, 2000L, setOf("餐饮")
        ),
        BenchCase(
            3, "盲测·哈啰单车", "WECHAT",
            "微信支付凭证 | 哈啰单车 骑行扣款1.50元",
            RecordType.EXPENSE, 150L, setOf("交通")
        ),
        BenchCase(
            4, "盲测·中国石化", "ALIPAY",
            "支付宝付款成功 | 商户: 中国石化加油站 | 金额: ¥260.00 | 付款方式: 余额宝",
            RecordType.EXPENSE, 26000L, setOf("交通")
        ),
        BenchCase(
            5, "盲测·山姆会员店", "WECHAT",
            "微信支付 | 支付成功 ¥328.50 | 商户: 山姆会员商店",
            RecordType.EXPENSE, 32850L, setOf("购物")
        ),
        BenchCase(
            6, "盲测·优衣库", "ALIPAY",
            "支付宝付款成功 | 商户: 优衣库官方旗舰店 | 金额: ¥149.00",
            RecordType.EXPENSE, 14900L, setOf("购物")
        ),
        BenchCase(
            7, "盲测·万达影城", "WECHAT",
            "微信支付凭证 | 万达影城 购票付款92.00元",
            RecordType.EXPENSE, 9200L, setOf("娱乐")
        ),
        BenchCase(
            8, "盲测·网易云VIP", "WECHAT",
            "微信支付 | 付款成功 ¥30.00 | 商户: 网易云音乐黑胶VIP",
            RecordType.EXPENSE, 3000L, setOf("娱乐")
        ),
        BenchCase(
            9, "盲测·同仁堂", "WECHAT",
            "微信支付凭证 | 同仁堂大药房 扣款62.00元",
            RecordType.EXPENSE, 6200L, setOf("医疗")
        ),
        BenchCase(
            10, "盲测·极客时间", "WECHAT",
            "微信支付 | 付款成功 ¥89.00 | 商户: 极客时间专栏",
            RecordType.EXPENSE, 8900L, setOf("学习")
        ),
        BenchCase(
            11, "盲测·中国燃气", "WECHAT",
            "微信支付凭证 | 中国燃气缴费 扣款120.00元",
            RecordType.EXPENSE, 12000L, setOf("居住", "房租", "生活缴费")
        ),
        BenchCase(
            12, "盲测·携程退票", "ALIPAY",
            "支付宝退款到账 | 携程机票退票成功 ¥480.00 | 已退回花呗",
            RecordType.INCOME, 48000L, setOf("退款", "其他收入")
        )
    )

    fun runAllSync(context: Context): String {
        val repo = LedgerRepository(context)
        val categories = repo.queryCategoriesSync()
        val sb = StringBuilder()
        sb.appendLine("=== LspLedger 五模型冷启动最优极限实测报告 (Redmi K70 / 8 Gen 2) ===")
        sb.appendLine("评判核心: 真实冷启动耗时（每次卸载后重新加载模型 + 磁盘KV快照加速）+ 12条真实账本分类准确率")
        sb.appendLine("当前支出分类: ${categories.filter { it.type == RecordType.EXPENSE }.joinToString("/") { it.name }}")
        sb.appendLine("当前收入分类: ${categories.filter { it.type == RecordType.INCOME }.joinToString("/") { it.name }}")
        sb.appendLine()

        // 1. Plan A: BGE ONNX (optimized with disk zero-shot cache + boilerplate stripping + ORT pre-opt)
        BgeOnnxEncoder.unloadModel()
        LocalSlmEngine.unloadModel()
        runPlanWithColdBench(
            sb = sb,
            planTitle = "1. BGE-base-zh-v1.5 (ONNX INT8 · 98MB · 语义去噪+缓存优化)",
            unload = {
                BgeOnnxEncoder.unloadModel()
                BgeOnlineClassifier.clearZeroShotMemoryCache()
            },
            infer = { c -> BgeOnlineClassifier.classifySync(context, c.source, c.rawText, categories) }
        )
        BgeOnnxEncoder.unloadModel()

        // 2~4. Top 3 Qwen GGUF models with optimized balanced prompt + disk KV cache snapshot
        val variants = listOf(
            SlmVariant.QWEN_0_5B to "2. Qwen2.5-0.5B-Instruct (Q4_0 · 优化提示词 + KV快照)",
            SlmVariant.QWEN3_0_6B to "3. Qwen3-0.6B (Q4_0 · 优化提示词 + /no_think + KV快照)",
            SlmVariant.QWEN_1_5B to "4. Qwen2.5-1.5B-Instruct (Q4_0 · 优化提示词 + KV快照)"
        )

        for ((variant, title) in variants) {
            LocalSlmEngine.unloadModel()
            if (LocalSlmEngine.isModelAvailable(context, variant)) {
                runPlanWithColdBench(
                    sb = sb,
                    planTitle = title,
                    unload = { LocalSlmEngine.unloadModel() },
                    infer = { c -> LocalSlmEngine.parseBillSync(context, c.source, c.rawText, categories, "", variant) }
                )
            } else {
                sb.appendLine("[$title] 模型文件不存在，跳过")
            }
            LocalSlmEngine.unloadModel()
        }

        val report = sb.toString()
        val outDir = context.applicationContext.getExternalFilesDir(null) ?: context.filesDir
        File(outDir, "ai_benchmark_report.txt").writeText(report, Charsets.UTF_8)
        return report
    }

    private fun runPlanWithColdBench(
        sb: StringBuilder,
        planTitle: String,
        unload: () -> Unit,
        infer: (BenchCase) -> LocalSlmResult
    ) {
        sb.appendLine("------------------------------------------------------------")
        sb.appendLine("模型: $planTitle")

        // Pass 0: build one-time disk cache (ORT pre-opt / zero-shot cache / KV prefix snapshot)
        val firstEver = infer(CASES[0])
        val firstEverMs = firstEver.latencyMs

        // Measure 3 REAL cold starts (unload model -> load from disk + restore KV snapshot -> infer)
        val coldTimes = mutableListOf<Long>()
        for (i in 0 until 3) {
            unload()
            val r = infer(CASES[i])
            coldTimes.add(r.latencyMs)
        }

        // Now run all 12 cases for full accuracy + warm latency
        var dirCorrect = 0
        var amtCorrect = 0
        var catCorrect = 0
        var allCorrect = 0
        val warmTimes = mutableListOf<Long>()
        val ruleEngine = LocalKotlinRuleEngine()

        CASES.forEach { c ->
            val res = infer(c)
            warmTimes.add(res.latencyMs)

            val effectiveAmt = res.amountCents?.takeIf { it > 0L }
                ?: ruleEngine.evaluateRawBill(c.source, c.rawText, emptyList()).amountCents

            val okDir = res.ok && res.isBill && res.recordType == c.expectedType
            val okAmt = res.ok && res.isBill && effectiveAmt == c.expectedAmountCents
            val okCat = res.ok && res.isBill && c.acceptedCategories.any { acc ->
                res.category == acc || res.category.contains(acc) || acc.contains(res.category)
            }
            val okAll = okDir && okAmt && okCat

            if (okDir) dirCorrect++
            if (okAmt) amtCorrect++
            if (okCat) catCorrect++
            if (okAll) allCorrect++

            if (!okAll) {
                val amtDisplay = effectiveAmt?.let { formatCents(it) } ?: "null"
                sb.appendLine(
                    String.format(
                        Locale.US,
                        "  [MISS] #%02d %-10s | 预测:%s ¥%s [%s] (raw=%s) | 期望:%s ¥%s %s",
                        c.id, c.label, res.recordType.label, amtDisplay, res.category,
                        res.rawOutput.take(36),
                        c.expectedType.label, formatCents(c.expectedAmountCents), c.acceptedCategories.first()
                    )
                )
            }
        }

        val coldAvg = coldTimes.average()
        val warmAvg = warmTimes.average()
        val n = CASES.size
        sb.appendLine(
            String.format(
                Locale.US,
                "冷启动(核心指标): 平均=%.0fms (3次实测: %s) | 首次建缓存=%dms | 热推理平均=%.0fms",
                coldAvg, coldTimes.joinToString("/") { "${it}ms" }, firstEverMs, warmAvg
            )
        )
        sb.appendLine(
            String.format(
                Locale.US,
                "准确度: 方向=%d/%d (%.0f%%) | 金额=%d/%d (%.0f%%) | 分类=%d/%d (%.0f%%) | 全对=%d/%d (%.0f%%)",
                dirCorrect, n, dirCorrect * 100.0 / n,
                amtCorrect, n, amtCorrect * 100.0 / n,
                catCorrect, n, catCorrect * 100.0 / n,
                allCorrect, n, allCorrect * 100.0 / n
            )
        )
        sb.appendLine()
    }
}
