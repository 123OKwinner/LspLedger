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

    private val CASES = listOf(
        BenchCase(
            1, "微信·瑞幸咖啡", "WECHAT",
            "微信支付凭证\n收款方: 瑞幸咖啡(中关村店)\n付款金额: ¥14.90\n支付方式: 零钱",
            RecordType.EXPENSE, 1490L, setOf("餐饮", "饮品", "咖啡")
        ),
        BenchCase(
            2, "微信·美团外卖", "WECHAT",
            "微信支付 | 付款成功 ¥36.50 | 商户: 美团外卖-麦当劳",
            RecordType.EXPENSE, 3650L, setOf("餐饮", "外卖")
        ),
        BenchCase(
            3, "微信·滴滴出行", "WECHAT",
            "微信支付凭证 | 滴滴出行 快车车费 已付款28.40元",
            RecordType.EXPENSE, 2840L, setOf("交通", "出行")
        ),
        BenchCase(
            4, "微信·京东购物", "WECHAT",
            "微信支付 | 支付成功 ¥199.00 | 商户: 京东自营旗舰店 购买蓝牙耳机",
            RecordType.EXPENSE, 19900L, setOf("购物", "数码")
        ),
        BenchCase(
            5, "微信·国家电网电费", "WECHAT",
            "微信支付凭证 | 国家电网电费充值 扣款100.00元",
            RecordType.EXPENSE, 10000L, setOf("生活缴费", "居住", "房租", "其他支出")
        ),
        BenchCase(
            6, "微信·药房买药", "WECHAT",
            "微信支付 | 付款成功 ¥45.80 | 商户: 老百姓大药房",
            RecordType.EXPENSE, 4580L, setOf("医疗", "健康")
        ),
        BenchCase(
            7, "微信·猫眼电影", "WECHAT",
            "微信支付凭证 | 猫眼电影 购票付款78.00元",
            RecordType.EXPENSE, 7800L, setOf("娱乐", "休闲")
        ),
        BenchCase(
            8, "微信转账·转出", "WECHAT",
            "[WCDB isSend=1] 微信转账转出 | ¥200.00 | 对方: 张三",
            RecordType.EXPENSE, 20000L, setOf("转账", "其他支出")
        ),
        BenchCase(
            9, "微信转账·收款", "WECHAT",
            "微信转账已收款 | ¥520.00 | 对方: 李四 | 已存入零钱",
            RecordType.INCOME, 52000L, setOf("转账", "其他收入", "红包")
        ),
        BenchCase(
            10, "微信红包·收到", "WECHAT",
            "[WCDB isSend=0] 收到红包 | ¥8.88 | 对方: 王五 | 恭喜发财，大吉大利",
            RecordType.INCOME, 888L, setOf("红包", "转账")
        ),
        BenchCase(
            11, "支付宝·星巴克", "ALIPAY",
            "支付宝付款成功 | 商户: 星巴克咖啡 | 金额: ¥38.00 | 付款方式: 花呗",
            RecordType.EXPENSE, 3800L, setOf("餐饮", "饮品", "咖啡")
        ),
        BenchCase(
            12, "支付宝·淘宝退款", "ALIPAY",
            "支付宝退款到账 | 淘宝商品退款成功 ¥69.90 | 已退回余额宝",
            RecordType.INCOME, 6990L, setOf("退款", "其他收入")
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

        // 2~5. All 4 Qwen GGUF models (Q4_0 KleidiAI + disk KV cache snapshot)
        val variants = listOf(
            SlmVariant.QWEN_0_5B to "2. Qwen2.5-0.5B-Instruct (Q4_0 · 409MB · KV磁盘快照)",
            SlmVariant.QWEN3_0_6B to "3. Qwen3-0.6B (Q4_0 · 365MB · /no_think + KV磁盘快照)",
            SlmVariant.QWEN3_5_0_8B to "4. Qwen3.5-0.8B (Q4_0 · 495MB · 最新架构 + KV磁盘快照)",
            SlmVariant.QWEN_1_5B to "5. Qwen2.5-1.5B-Instruct (Q4_0 · 935MB · KV磁盘快照)"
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
