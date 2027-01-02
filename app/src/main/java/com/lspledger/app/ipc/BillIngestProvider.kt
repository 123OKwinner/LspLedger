package com.lspledger.app.ipc

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import com.lspledger.app.data.AppLogStore
import com.lspledger.app.data.AppPreferences
import com.lspledger.app.data.LedgerRepository
import com.lspledger.app.data.RecordType
import com.lspledger.app.data.formatCents
import com.lspledger.app.engine.LocalKotlinRuleEngine
import com.lspledger.app.engine.LocalSlmEngine
import com.lspledger.app.overlay.FloatingConfirmService
import com.lspledger.app.overlay.PendingAiTracker
import com.lspledger.app.overlay.SuperIslandNotifier
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Cross-process bill ingestion provider called by LSPosed hooks running inside
 * WeChat / Alipay / UnionPay processes (or by LspLedger itself in sandbox tests).
 *
 * Strictly validates the caller UID against an explicit allowlist of payment apps.
 */
class BillIngestProvider : ContentProvider() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val slmExecutor = Executors.newSingleThreadExecutor()

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val result = Bundle()
        if (method != METHOD_INGEST_BILL || extras == null) {
            result.putBoolean(KEY_OK, false)
            result.putString(KEY_STATUS, "INVALID_METHOD")
            return result
        }

        val ctx = context ?: return result.apply {
            putBoolean(KEY_OK, false)
            putString(KEY_STATUS, "NO_CONTEXT")
        }

        if (!isAllowedCaller(ctx)) {
            Log.w(TAG, "event=ingest_rejected uid=${Binder.getCallingUid()}")
            result.putBoolean(KEY_OK, false)
            result.putString(KEY_STATUS, "UNAUTHORIZED_CALLER")
            return result
        }

        val source = extras.getString(KEY_SOURCE)?.ifBlank { "UNKNOWN" } ?: "UNKNOWN"
        val rawText = extras.getString(KEY_RAW_TEXT)?.trim()?.take(8000).orEmpty()
        val bypassDedup = extras.getBoolean(KEY_BYPASS_DEDUP, false)
        if (rawText.isEmpty()) {
            result.putBoolean(KEY_OK, false)
            result.putString(KEY_STATUS, "EMPTY_TEXT")
            return result
        }

        val repo = LedgerRepository(ctx)
        val engine = LocalKotlinRuleEngine()
        val prefs = AppPreferences(ctx)

        val customRules = repo.queryCustomRulesSync()
        val match = engine.evaluateRawBill(source, rawText, customRules)
        val amountCents = match.amountCents
        val isPendingIncomingNotice = !rawText.contains("isSend=1") && (
            rawText.contains("待你收款") ||
                rawText.contains("收到微信转账待收款") ||
                (rawText.contains("请收款") && !rawText.contains("已收款"))
            )

        if (!bypassDedup) {
            // Cross-source 60s dedup for bank SMS:
            // If SMS mentions WeChat/Alipay/Tenpay, yield 3s first so the payment app hook finishes
            // recording; if WeChat/Alipay already caught this exact amount within 60s, skip SMS to
            // prevent double popups. If WeChat missed it, SMS seamlessly catches it as fallback!
            if (source.startsWith("SMS") && amountCents != null && amountCents > 0L) {
                val mentionsThirdPartyWallet = rawText.contains("财付通") ||
                    rawText.contains("微信支付") ||
                    rawText.contains("支付宝")
                if (mentionsThirdPartyWallet) {
                    runCatching { Thread.sleep(3_000L) }
                }
                if (repo.hasRecentAnySourceBillSync(amountCents, windowMs = 60_000L)) {
                    Log.i(TAG, "event=sms_deduped_cross_source amt=$amountCents")
                    result.putBoolean(KEY_OK, true)
                    result.putString(KEY_STATUS, "SMS_DEDUPED_CROSS_SOURCE")
                    return result
                }
            }

            if (!isPendingIncomingNotice && !tryClaimInFlight(source, amountCents, rawText)) {
                Log.i(TAG, "event=ingest_deduped_inflight source=$source amt=$amountCents")
                result.putBoolean(KEY_OK, true)
                result.putString(KEY_STATUS, "DEDUPED")
                return result
            }
            if (repo.isDuplicateRecentEventSync(source, amountCents, rawText)) {
                Log.i(TAG, "event=ingest_deduped source=$source")
                result.putBoolean(KEY_OK, true)
                result.putString(KEY_STATUS, "DEDUPED")
                return result
            }
        }

        // Pure Local AI recognition pipeline (Plan A: BGE / Plan B: Qwen 1.5B / Plan C: Qwen 3B)
        val shouldUseLocalSlm = prefs.isLocalSlmEnabled() &&
            LocalSlmEngine.isSelectedBackendReady(ctx)
        val autoRecordToastOnly = prefs.isAutoRecordToastOnly() && !bypassDedup

        if (shouldUseLocalSlm) {
            val categories = repo.queryCategoriesSync()
            val habitPrompt = prefs.aiConfig.value.customHabitPrompt
            val isFastPlanB = prefs.getLocalAiBackend() == com.lspledger.app.data.LocalAiBackend.PLAN_A_BGE

            // Graceful head-start pipeline for Plan B (1.5B) & Plan C (3B) in Manual Confirmation Mode:
            // t=0ms: AI starts immediately in background while WeChat/Alipay finishes its own payment animation.
            // t=1200ms: Bottom sheet glides up smoothly (not abrupt!), and AI already has a 1.2s head-start.
            val isIncomingPending = !rawText.contains("isSend=1") && (
                rawText.contains("待你收款") ||
                    rawText.contains("收到微信转账待收款") ||
                    (rawText.contains("请收款") && !rawText.contains("已收款"))
                )
            if (!autoRecordToastOnly && !isFastPlanB && !isIncomingPending && amountCents != null && amountCents > 0L && Settings.canDrawOverlays(ctx)) {
                val instantType = LocalSlmEngine.detectDefiniteDirection(rawText) ?: match.recordType
                val fallbackCat = if (instantType == RecordType.EXPENSE) "其他" else "其他收入"
                val initialCat = categories.firstOrNull { it.type == instantType && it.name == match.category }?.name
                    ?: fallbackCat
                repo.recordRawEventSync(
                    source = source,
                    rawText = rawText,
                    amountCents = amountCents,
                    matchedCategory = initialCat,
                    confidence = 0.90f,
                    status = "PENDING_OVERLAY_SLM"
                )
                // Run AI inside the active Binder call (all Xposed hooks dispatch on background executors)
                // so HyperOS GreezeManager CANNOT freeze LspLedger mid-inference!
                val t0 = System.currentTimeMillis()
                val slm = LocalSlmEngine.parseBillWithSelectedBackend(
                    context = ctx,
                    source = source,
                    rawText = rawText,
                    categories = categories,
                    customHabitPrompt = habitPrompt
                )
                AppLogStore.log(
                    ctx,
                    "AI",
                    "src=$source sync_binder ok=${slm.ok} ${slm.recordType.dbValue} cat=${slm.category} ${slm.latencyMs}ms"
                )
                val elapsed = System.currentTimeMillis() - t0
                if (elapsed < OVERLAY_HEADSTART_DELAY_MS) {
                    runCatching { Thread.sleep(OVERLAY_HEADSTART_DELAY_MS - elapsed) }
                }
                if (slm.ok) {
                    val finalAmt = slm.amountCents?.takeIf { it > 0L } ?: amountCents
                    val merchantHint = extractMerchantFromRaw(rawText).ifBlank { slm.note }
                    val rememberedCat = repo.findPreferredCategoryForMerchantSync(merchantHint, slm.recordType)
                    val finalCat = rememberedCat ?: slm.category
                    val summaryText = slm.note.ifBlank { merchantHint.ifBlank { rawText } }
                    FloatingConfirmService.show(
                        context = ctx,
                        source = source,
                        rawText = summaryText,
                        amountCents = finalAmt,
                        type = slm.recordType,
                        suggestedCategory = finalCat
                    )
                } else {
                    FloatingConfirmService.show(
                        context = ctx,
                        source = source,
                        rawText = rawText,
                        amountCents = amountCents,
                        type = instantType,
                        suggestedCategory = initialCat
                    )
                }
                result.putBoolean(KEY_OK, true)
                result.putString(KEY_STATUS, "SLM_SYNC_OVERLAY_SHOWN")
                return result
            }

            val runSlmBlock: () -> Unit = {
                val slm = LocalSlmEngine.parseBillWithSelectedBackend(
                    context = ctx,
                    source = source,
                    rawText = rawText,
                    categories = categories,
                    customHabitPrompt = habitPrompt
                )
                AppLogStore.log(
                    ctx,
                    "AI",
                    "src=$source ok=${slm.ok} isBill=${slm.isBill} ${slm.recordType.dbValue} amt=${slm.amountCents ?: amountCents} cat=${slm.category} ${slm.latencyMs}ms"
                )

                // When handed over to Local AI, trust Local AI's full result (amount + type + category + note),
                // falling back to regex amount only if Local AI couldn't extract a positive amount.
                val finalAmount = slm.amountCents?.takeIf { it > 0L } ?: amountCents?.takeIf { it > 0L }
                val finalType = if (slm.ok) slm.recordType else match.recordType
                val merchantHint = extractMerchantFromRaw(rawText).ifBlank { slm.note }
                val rememberedCat = repo.findPreferredCategoryForMerchantSync(merchantHint, finalType)
                val finalCategory = rememberedCat ?: (if (slm.ok) slm.category else match.category)
                val displayText = if (slm.ok && slm.note.isNotBlank()) {
                    "${slm.note} · [本地AI ${slm.latencyMs}ms] $rawText"
                } else {
                    rawText
                }

                if (slm.ok && !slm.isBill && !bypassDedup) {
                    repo.recordRawEventSync(
                        source = source,
                        rawText = rawText,
                        amountCents = finalAmount,
                        matchedCategory = finalCategory,
                        confidence = 0.0f,
                        status = "SLM_IGNORED"
                    )
                } else if (finalAmount == null || finalAmount <= 0L) {
                    if (!bypassDedup) {
                        repo.recordRawEventSync(
                            source = source,
                            rawText = rawText,
                            amountCents = null,
                            matchedCategory = finalCategory,
                            confidence = 0.0f,
                            status = "NO_AMOUNT"
                        )
                    } else if (Settings.canDrawOverlays(ctx)) {
                        mainHandler.post {
                            FloatingConfirmService.show(
                                context = ctx,
                                source = source,
                                rawText = displayText,
                                amountCents = 0L,
                                type = finalType,
                                suggestedCategory = finalCategory
                            )
                        }
                    }
                } else if (autoRecordToastOnly || !Settings.canDrawOverlays(ctx)) {
                    val catId = repo.findCategoryIdByNameSync(finalCategory, finalType)
                    val cleanNote = slm.note.ifBlank { match.merchant }
                    repo.addTransactionSync(
                        type = finalType,
                        amountCents = finalAmount,
                        categoryId = catId,
                        tags = listOf(sourceToTag(source), if (autoRecordToastOnly) "自动记账" else "本地AI"),
                        note = cleanNote,
                        source = source
                    )
                    repo.recordRawEventSync(
                        source = source,
                        rawText = rawText,
                        amountCents = finalAmount,
                        matchedCategory = finalCategory,
                        confidence = if (slm.ok) 0.95f else match.confidence,
                        status = if (autoRecordToastOnly) "AUTO_RECORDED_AI" else "AUTO_NO_OVERLAY_PERM"
                    )
                    val islandShown = if (autoRecordToastOnly) {
                        SuperIslandNotifier.notifyAutoRecorded(
                            context = ctx,
                            type = finalType,
                            category = finalCategory,
                            amountCents = finalAmount,
                            note = cleanNote
                        )
                    } else {
                        false
                    }
                    if (!islandShown) {
                        val toastMsg = if (autoRecordToastOnly) {
                            "已自动记账：${finalType.label} · $finalCategory · ¥${formatCents(finalAmount)}"
                        } else {
                            "LspLedger 本地 AI 已记录：${finalType.label} · $finalCategory · ¥${formatCents(finalAmount)}"
                        }
                        showToast(ctx, toastMsg)
                    }
                } else {
                    repo.recordRawEventSync(
                        source = source,
                        rawText = rawText,
                        amountCents = finalAmount,
                        matchedCategory = finalCategory,
                        confidence = if (slm.ok) 0.95f else match.confidence,
                        status = if (slm.ok) "PENDING_OVERLAY_SLM" else "PENDING_OVERLAY"
                    )
                    mainHandler.postDelayed({
                        FloatingConfirmService.show(
                            context = ctx,
                            source = source,
                            rawText = displayText,
                            amountCents = finalAmount,
                            type = finalType,
                            suggestedCategory = finalCategory
                        )
                    }, if (isFastPlanB && !bypassDedup) BGE_GRACEFUL_DELAY_MS else 0L)
                }
            }

            // Run inside the active Binder call (all Xposed hooks dispatch on dedicated background executors)
            // so HyperOS GreezeManager CANNOT freeze LspLedger before AI finishes & opens the overlay/Toast!
            runSlmBlock()
            result.putBoolean(KEY_OK, true)
            result.putString(KEY_STATUS, "SLM_SYNC_DONE")
            return result
        }

        if (amountCents == null || amountCents <= 0L) {
            if (!bypassDedup) {
                repo.recordRawEventSync(
                    source = source,
                    rawText = rawText,
                    amountCents = null,
                    matchedCategory = match.category,
                    confidence = match.confidence,
                    status = "NO_AMOUNT"
                )
            } else if (Settings.canDrawOverlays(ctx)) {
                // Manual replay of a raw event without parsed amount: still pop up bottom overlay so user can type amount
                mainHandler.post {
                    FloatingConfirmService.show(
                        context = ctx,
                        source = source,
                        rawText = rawText,
                        amountCents = 0L,
                        type = match.recordType,
                        suggestedCategory = match.category
                    )
                }
                result.putBoolean(KEY_OK, true)
                result.putString(KEY_STATUS, "REPLAY_OVERLAY_MANUAL_AMOUNT")
                return result
            }
            result.putBoolean(KEY_OK, true)
            result.putString(KEY_STATUS, "NO_AMOUNT")
            return result
        }

        // Manual confirmation popup vs Full-auto Toast-only recording
        if (!autoRecordToastOnly && Settings.canDrawOverlays(ctx)) {
            repo.recordRawEventSync(
                source = source,
                rawText = rawText,
                amountCents = amountCents,
                matchedCategory = match.category,
                confidence = match.confidence,
                status = "PENDING_OVERLAY"
            )
            mainHandler.post {
                FloatingConfirmService.show(
                    context = ctx,
                    source = source,
                    rawText = rawText,
                    amountCents = amountCents,
                    type = match.recordType,
                    suggestedCategory = match.category
                )
            }
            result.putBoolean(KEY_OK, true)
            result.putString(KEY_STATUS, "PENDING_OVERLAY")
        } else {
            val catId = repo.findCategoryIdByNameSync(match.category, match.recordType)
            repo.addTransactionSync(
                type = match.recordType,
                amountCents = amountCents,
                categoryId = catId,
                tags = (listOf(sourceToTag(source), if (autoRecordToastOnly) "自动记账" else "待确认") + match.tags).distinct(),
                note = match.merchant,
                source = source
            )
            repo.recordRawEventSync(
                source = source,
                rawText = rawText,
                amountCents = amountCents,
                matchedCategory = match.category,
                confidence = match.confidence,
                status = if (autoRecordToastOnly) "AUTO_RECORDED_AI" else "AUTO_NO_OVERLAY_PERM"
            )
            val islandShown = if (autoRecordToastOnly) {
                SuperIslandNotifier.notifyAutoRecorded(
                    context = ctx,
                    type = match.recordType,
                    category = match.category,
                    amountCents = amountCents,
                    note = match.merchant
                )
            } else {
                false
            }
            if (!islandShown) {
                showToast(ctx, "已自动记账：${match.recordType.label} · ${match.category} · ¥${formatCents(amountCents)}")
            }
            result.putBoolean(KEY_OK, true)
            result.putString(KEY_STATUS, if (autoRecordToastOnly) "AUTO_RECORDED_AI" else "AUTO_NO_OVERLAY_PERM")
        }

        return result
    }

    private fun isAllowedCaller(context: Context): Boolean {
        val callingUid = Binder.getCallingUid()
        if (callingUid == android.os.Process.myUid()) return true
        val packages = context.packageManager.getPackagesForUid(callingUid) ?: return false
        return packages.any { it in ALLOWED_CALLER_PACKAGES }
    }

    private fun showToast(context: Context, message: String) {
        mainHandler.post {
            Toast.makeText(context.applicationContext, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun extractMerchantFromRaw(rawText: String): String {
        Regex("商户:([^|\\n<]{1,32})").find(rawText)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { return it }
        Regex("<display_name>(?:<!\\[CDATA\\[)?([^<\\]]{1,32})(?:\\]\\]>)?</display_name>")
            .find(rawText)?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.isNotEmpty() && it != "微信支付" }
            ?.let { return it }
        return ""
    }

    private fun sourceToTag(source: String): String = when {
        source.startsWith("WECHAT") -> "微信"
        source.startsWith("ALIPAY") -> "支付宝"
        source.startsWith("UNIONPAY") -> "云闪付"
        source.startsWith("SMS") -> "银行短信"
        source == "SANDBOX" -> "模拟"
        else -> source
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    companion object {
        const val TAG = "LspLedgerIngest"
        const val AUTHORITY = "com.lspledger.app.ingest"
        val CONTENT_URI: Uri = Uri.parse("content://$AUTHORITY")
        const val METHOD_INGEST_BILL = "ingest_bill"
        const val KEY_SOURCE = "source"
        const val KEY_RAW_TEXT = "raw_text"
        const val KEY_BYPASS_DEDUP = "bypass_dedup"
        const val KEY_OK = "ok"
        const val KEY_STATUS = "status"
        private const val OVERLAY_HEADSTART_DELAY_MS = 1200L
        private const val BGE_GRACEFUL_DELAY_MS = 800L
        private const val IN_FLIGHT_DEDUP_WINDOW_MS = 8_000L

        private val dedupLock = Any()
        private val recentInFlightKeys = LinkedHashMap<String, Long>()

        private fun tryClaimInFlight(source: String, amountCents: Long?, rawText: String): Boolean {
            val now = System.currentTimeMillis()
            val prefix = source.substringBefore('_')
            val key = if (amountCents != null && amountCents > 0L) {
                "$prefix:$amountCents"
            } else {
                "$prefix:RAW:${rawText.take(80).hashCode()}"
            }
            synchronized(dedupLock) {
                val it = recentInFlightKeys.entries.iterator()
                while (it.hasNext()) {
                    if (now - it.next().value > IN_FLIGHT_DEDUP_WINDOW_MS) {
                        it.remove()
                    }
                }
                val prev = recentInFlightKeys[key]
                if (prev != null && now - prev <= IN_FLIGHT_DEDUP_WINDOW_MS) {
                    return false
                }
                recentInFlightKeys[key] = now
                return true
            }
        }

        private val ALLOWED_CALLER_PACKAGES = setOf(
            "com.lspledger.app",
            "com.tencent.mm",
            "com.eg.android.AlipayGphone",
            "com.unionpay",
            "com.android.mms",
            "com.google.android.apps.messaging",
            "com.samsung.android.messaging"
        )
    }
}
