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
import java.util.concurrent.Executors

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

        if (!bypassDedup && repo.isDuplicateRecentEventSync(source, amountCents, rawText)) {
            Log.i(TAG, "event=ingest_deduped source=$source")
            result.putBoolean(KEY_OK, true)
            result.putString(KEY_STATUS, "DEDUPED")
            return result
        }

        // Pure Local AI recognition pipeline (Plan A: BGE / Plan B: Qwen 1.5B / Plan C: Qwen 3B)
        val shouldUseLocalSlm = prefs.isLocalSlmEnabled() &&
            LocalSlmEngine.isSelectedBackendReady(ctx)

        if (shouldUseLocalSlm) {
            val categories = repo.queryCategoriesSync()
            val habitPrompt = prefs.aiConfig.value.customHabitPrompt
            val isFastPlanB = prefs.getLocalAiBackend() == com.lspledger.app.data.LocalAiBackend.PLAN_B_SEMANTIC

            // For Plan B (1.5B) & Plan C (3B): 0ms instant bottom sheet + async background AI highlight!
            // Amount & direction are already deterministic (100% accurate); LLM highlights the exact category once ready.
            val isIncomingPending = !rawText.contains("isSend=1") && (
                rawText.contains("待你收款") ||
                    rawText.contains("收到微信转账待收款") ||
                    (rawText.contains("请收款") && !rawText.contains("已收款"))
                )
            if (!isFastPlanB && !isIncomingPending && amountCents != null && amountCents > 0L && Settings.canDrawOverlays(ctx)) {
                val instantType = LocalSlmEngine.detectDefiniteDirection(rawText) ?: match.recordType
                val fallbackCat = if (instantType == RecordType.EXPENSE) "其他支出" else "其他收入"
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
                AppLogStore.log(
                    ctx,
                    "AI",
                    "src=$source instant_popup=true type=${instantType.dbValue} amt=$amountCents backend=${prefs.getLocalAiBackend().label}"
                )
                mainHandler.post {
                    FloatingConfirmService.show(
                        context = ctx,
                        source = source,
                        rawText = rawText,
                        amountCents = amountCents,
                        type = instantType,
                        suggestedCategory = initialCat,
                        autoRunLocalAi = true
                    )
                }
                result.putBoolean(KEY_OK, true)
                result.putString(KEY_STATUS, "SLM_INSTANT_OVERLAY_ASYNC_AI")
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
                val finalCategory = if (slm.ok) slm.category else match.category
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
                } else if (Settings.canDrawOverlays(ctx)) {
                    repo.recordRawEventSync(
                        source = source,
                        rawText = rawText,
                        amountCents = finalAmount,
                        matchedCategory = finalCategory,
                        confidence = if (slm.ok) 0.95f else match.confidence,
                        status = if (slm.ok) "PENDING_OVERLAY_SLM" else "PENDING_OVERLAY"
                    )
                    mainHandler.post {
                        FloatingConfirmService.show(
                            context = ctx,
                            source = source,
                            rawText = displayText,
                            amountCents = finalAmount,
                            type = finalType,
                            suggestedCategory = finalCategory
                        )
                    }
                } else {
                    val catId = repo.findCategoryIdByNameSync(finalCategory, finalType)
                    repo.addTransactionSync(
                        type = finalType,
                        amountCents = finalAmount,
                        categoryId = catId,
                        tags = listOf(sourceToTag(source), if (slm.ok) "本地AI" else "待确认"),
                        note = slm.note.ifBlank { match.merchant },
                        source = source
                    )
                    repo.recordRawEventSync(
                        source = source,
                        rawText = rawText,
                        amountCents = finalAmount,
                        matchedCategory = finalCategory,
                        confidence = if (slm.ok) 0.95f else match.confidence,
                        status = "AUTO_NO_OVERLAY_PERM"
                    )
                    showToast(ctx, "LspLedger 本地 AI 已记录（授予悬浮窗权限可每次弹窗确认）")
                }
            }

            if (isFastPlanB) {
                // Plan B (~20ms): run inside active Binder call so HyperOS cannot freeze process before popup opens
                runSlmBlock()
                result.putBoolean(KEY_OK, true)
                result.putString(KEY_STATUS, "SLM_PLAN_B_DONE")
            } else {
                // Plan C (~1-2s): run asynchronously so payment app Binder thread never blocks
                slmExecutor.execute(runSlmBlock)
                result.putBoolean(KEY_OK, true)
                result.putString(KEY_STATUS, "SLM_ASYNC_PROCESSING")
            }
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

        // Always pop up the bottom confirmation sheet so the user confirms every bill before saving
        if (Settings.canDrawOverlays(ctx)) {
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
                tags = (listOf(sourceToTag(source), "待确认") + match.tags).distinct(),
                note = match.merchant,
                source = source
            )
            repo.recordRawEventSync(
                source = source,
                rawText = rawText,
                amountCents = amountCents,
                matchedCategory = match.category,
                confidence = match.confidence,
                status = "AUTO_NO_OVERLAY_PERM"
            )
            showToast(ctx, "LspLedger 已记录（授予悬浮窗权限可每次弹窗确认）")
            result.putBoolean(KEY_OK, true)
            result.putString(KEY_STATUS, "AUTO_NO_OVERLAY_PERM")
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

    private fun sourceToTag(source: String): String = when (source) {
        "WECHAT" -> "微信"
        "ALIPAY" -> "支付宝"
        "UNIONPAY" -> "云闪付"
        "SANDBOX" -> "模拟"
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

        private val ALLOWED_CALLER_PACKAGES = setOf(
            "com.lspledger.app",
            "com.tencent.mm",
            "com.eg.android.AlipayGphone",
            "com.unionpay"
        )
    }
}
