package com.lspledger.app.engine

import android.util.Log

/**
 * Low-level JNI bridge to liblspledger_slm.so (statically linked llama.cpp, 16 KB ELF aligned).
 */
object LocalSlmNative {
    private const val TAG = "LspLedgerSLM"

    @Volatile
    var isLibraryLoaded: Boolean = false
        private set

    init {
        isLibraryLoaded = try {
            System.loadLibrary("lspledger_slm")
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to load liblspledger_slm.so: ${t.message}")
            false
        }
    }

    external fun nativeLoadModel(modelPath: String, nCtx: Int, nThreads: Int): Boolean
    external fun nativeLoadModelEx(
        modelPath: String,
        nCtx: Int,
        nThreadsDecode: Int,
        nThreadsBatch: Int,
        useExtraBufts: Boolean
    ): Boolean
    external fun nativeUnloadModel()
    external fun nativeIsLoaded(): Boolean
    external fun nativeInfer(prompt: String, maxTokens: Int): String
    external fun nativeInferWithPrefix(prefix: String, suffix: String, maxTokens: Int): String
    external fun nativeInferWithPrefixCache(prefix: String, suffix: String, cachePath: String, maxTokens: Int): String
    external fun nativeInferWithPrefixCacheGrammar(
        prefix: String,
        suffix: String,
        cachePath: String,
        grammar: String,
        maxTokens: Int
    ): String
}
