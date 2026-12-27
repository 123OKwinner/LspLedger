package com.lspledger.app.engine

import android.os.Build
import java.io.File

enum class CpuAiTier(val label: String) {
    FLAGSHIP_SME("ARMv9 SME/SVE2 旗舰加速"),
    HIGH_I8MM("ARMv8.2 i8mm+dotprod 加速"),
    STANDARD_NEON("ARM64 NEON 标准加速")
}

data class HardwareAiProfile(
    val socName: String,
    val deviceModel: String,
    val tier: CpuAiTier,
    val totalCores: Int,
    val bigCoreCount: Int,
    val maxFreqMhz: Int,
    val hasSme: Boolean,
    val hasSve2: Boolean,
    val hasI8mm: Boolean,
    val hasDotprod: Boolean,
    val slmDecodeThreads: Int,
    val slmPrefillThreads: Int,
    val bgeThreads: Int
) {
    val summaryBadge: String
        get() = "$socName · ${tier.label} · ${bigCoreCount}大核 (${slmDecodeThreads}/${slmPrefillThreads}线程)"
}

/**
 * Runtime SoC & CPU ISA capability detector.
 * Automatically adapts thread counts, prefill parallelism, and native kernel selection
 * across different Snapdragon / Dimensity / ARM64 devices (e.g. SM8850 8-big-core SME vs SM8550 5-big-core i8mm).
 */
object DeviceAiProfile {
    @Volatile
    private var cached: HardwareAiProfile? = null

    fun detect(): HardwareAiProfile {
        cached?.let { return it }

        val features = readCpuFeatures()
        val hasSme = "sme" in features || "smei8i32" in features
        val hasSve2 = "sve2" in features
        val hasI8mm = "i8mm" in features
        val hasDotprod = "asimddp" in features

        val tier = when {
            hasSme || hasSve2 -> CpuAiTier.FLAGSHIP_SME
            hasI8mm && hasDotprod -> CpuAiTier.HIGH_I8MM
            else -> CpuAiTier.STANDARD_NEON
        }

        val totalCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
        val freqsMhz = readCoreMaxFreqsMhz(totalCores)
        val topFreq = freqsMhz.maxOrNull() ?: 2800
        // Count performance/prime cores (>= 70% of top frequency or >= 2.6 GHz)
        val bigCores = if (freqsMhz.isNotEmpty()) {
            freqsMhz.count { it >= 2600 || it >= (topFreq * 0.70).toInt() }.coerceIn(2, totalCores)
        } else {
            totalCores.coerceIn(2, 4)
        }

        // Anti-stutter thread allocation: always reserve 2 cores on 8-big-core flagships (e.g. SM8850)
        // for foreground 120Hz UI / WeChat / Alipay so background AI never steals Prime cores.
        // Hybrid big.LITTLE chips (e.g. 8 Gen 2: 5 big + 3 small) cap at 4 threads, leaving 1 big + 3 little free.
        val slmDecodeThreads = when {
            bigCores >= 8 -> 4
            bigCores >= 5 -> 4
            else -> bigCores.coerceIn(2, 4)
        }
        val slmPrefillThreads = when {
            bigCores >= 8 -> 6
            bigCores >= 5 -> 4
            else -> bigCores.coerceIn(2, 4)
        }
        val bgeThreads = when {
            bigCores >= 8 -> 4
            bigCores >= 5 -> 4
            else -> bigCores.coerceIn(2, 4)
        }

        val socName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && Build.SOC_MODEL.isNotBlank() && Build.SOC_MODEL != "unknown") {
            Build.SOC_MODEL
        } else {
            Build.HARDWARE.ifBlank { "ARM64" }
        }

        val profile = HardwareAiProfile(
            socName = socName,
            deviceModel = "${Build.BRAND} ${Build.MODEL}".trim(),
            tier = tier,
            totalCores = totalCores,
            bigCoreCount = bigCores,
            maxFreqMhz = topFreq,
            hasSme = hasSme,
            hasSve2 = hasSve2,
            hasI8mm = hasI8mm,
            hasDotprod = hasDotprod,
            slmDecodeThreads = slmDecodeThreads,
            slmPrefillThreads = slmPrefillThreads,
            bgeThreads = bgeThreads
        )
        cached = profile
        return profile
    }

    private fun readCpuFeatures(): Set<String> {
        return runCatching {
            val line = File("/proc/cpuinfo").useLines { lines ->
                lines.firstOrNull { it.startsWith("Features", ignoreCase = true) }
            }.orEmpty()
            line.substringAfter(":", "")
                .trim()
                .split(Regex("\\s+"))
                .filter { it.isNotEmpty() }
                .map { it.lowercase() }
                .toSet()
        }.getOrDefault(emptySet())
    }

    private fun readCoreMaxFreqsMhz(totalCores: Int): List<Int> {
        val list = ArrayList<Int>(totalCores)
        for (i in 0 until totalCores) {
            val f = File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq")
            val khz = runCatching { f.readText().trim().toIntOrNull() }.getOrNull()
            if (khz != null && khz > 0) {
                list.add(khz / 1000)
            }
        }
        return list
    }
}
