#include <android/log.h>
#include <jni.h>
#include <algorithm>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"
#include "ggml-backend.h"

#define LOG_TAG "LspLedgerSLM"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

std::mutex g_mutex;
bool g_backend_initialized = false;
llama_model* g_model = nullptr;
llama_context* g_ctx = nullptr;
std::string g_loaded_path;

// KV Cache prefix state: keeps System Prompt + Few-Shot prefilled across calls
std::string g_cached_prefix_text;
int32_t g_cached_prefix_tokens = 0;

void quiet_log_callback(ggml_log_level level, const char* text, void* /*user_data*/) {
    if (level >= GGML_LOG_LEVEL_ERROR) {
        LOGE("%s", text ? text : "");
    }
}

void unload_locked() {
    if (g_ctx != nullptr) {
        llama_free(g_ctx);
        g_ctx = nullptr;
    }
    if (g_model != nullptr) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
    g_loaded_path.clear();
    g_cached_prefix_text.clear();
    g_cached_prefix_tokens = 0;
}

std::string sanitize_utf8(const std::string& input) {
    std::string out;
    out.reserve(input.size());
    size_t i = 0;
    const size_t n = input.size();
    while (i < n) {
        unsigned char c = static_cast<unsigned char>(input[i]);
        if (c < 0x80) {
            if (c != 0) out.push_back(static_cast<char>(c));
            i += 1;
        } else if ((c & 0xE0) == 0xC0 && i + 1 < n &&
                   (static_cast<unsigned char>(input[i + 1]) & 0xC0) == 0x80) {
            out.append(input, i, 2);
            i += 2;
        } else if ((c & 0xF0) == 0xE0 && i + 2 < n &&
                   (static_cast<unsigned char>(input[i + 1]) & 0xC0) == 0x80 &&
                   (static_cast<unsigned char>(input[i + 2]) & 0xC0) == 0x80) {
            out.append(input, i, 3);
            i += 3;
        } else if ((c & 0xF8) == 0xF0 && i + 3 < n &&
                   (static_cast<unsigned char>(input[i + 1]) & 0xC0) == 0x80 &&
                   (static_cast<unsigned char>(input[i + 2]) & 0xC0) == 0x80 &&
                   (static_cast<unsigned char>(input[i + 3]) & 0xC0) == 0x80) {
            out.append(input, i, 4);
            i += 4;
        } else {
            i += 1;
        }
    }
    return out;
}

bool decode_tokens(llama_context* ctx, const std::vector<llama_token>& tokens) {
    const int32_t total = static_cast<int32_t>(tokens.size());
    const int32_t chunk_size = 512;
    for (int32_t pos = 0; pos < total; pos += chunk_size) {
        int32_t n_eval = std::min(chunk_size, total - pos);
        llama_batch batch = llama_batch_get_one(const_cast<llama_token*>(tokens.data()) + pos, n_eval);
        if (llama_decode(ctx, batch) != 0) {
            return false;
        }
    }
    return true;
}

std::vector<llama_token> tokenize_text(const llama_vocab* vocab, const std::string& text, bool add_special) {
    int32_t n = -llama_tokenize(
        vocab, text.c_str(), static_cast<int32_t>(text.size()),
        nullptr, 0, add_special, true
    );
    if (n <= 0) return {};
    std::vector<llama_token> tokens(static_cast<size_t>(n));
    int32_t actual = llama_tokenize(
        vocab, text.c_str(), static_cast<int32_t>(text.size()),
        tokens.data(), static_cast<int32_t>(tokens.size()), add_special, true
    );
    if (actual <= 0) return {};
    tokens.resize(static_cast<size_t>(actual));
    return tokens;
}

}  // namespace

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_lspledger_app_engine_LocalSlmNative_nativeLoadModelEx(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring jModelPath,
    jint nCtx,
    jint nThreadsDecode,
    jint nThreadsBatch,
    jboolean useExtraBufts
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_backend_initialized) {
        llama_log_set(quiet_log_callback, nullptr);
        // Probe & load the highest-tier ARM64 CPU backend supported by this SoC at runtime.
        // Each variant's ggml_backend_score() runs safe armv8-a HWCAP checks (-fno-lto),
        // preventing SIGILL on Dimensity/older Snapdragon while unlocking i8mm/SVE2/SME on flagships.
        static const char* kCpuBackends[] = {
            "libggml-cpu-android_armv9.2_2.so",
            "libggml-cpu-android_armv9.2_1.so",
            "libggml-cpu-android_armv9.0_1.so",
            "libggml-cpu-android_armv8.6_1.so",
            "libggml-cpu-android_armv8.2_2.so",
            "libggml-cpu-android_armv8.2_1.so",
            "libggml-cpu-android_armv8.0_1.so",
        };
        bool loadedAny = false;
        for (const char* backendSo : kCpuBackends) {
            if (ggml_backend_load(backendSo) != nullptr) {
                LOGI("Selected optimal CPU backend: %s", backendSo);
                loadedAny = true;
                break;
            }
        }
        if (!loadedAny) {
            LOGW("No dynamic CPU backend matched; falling back to default ggml_backend_load_all");
            ggml_backend_load_all();
        }
        llama_backend_init();
        g_backend_initialized = true;
    }

    const char* pathChars = env->GetStringUTFChars(jModelPath, nullptr);
    if (!pathChars) return JNI_FALSE;
    std::string modelPath(pathChars);
    env->ReleaseStringUTFChars(jModelPath, pathChars);

    if (g_model != nullptr && g_ctx != nullptr && g_loaded_path == modelPath) {
        return JNI_TRUE;
    }

    unload_locked();

    llama_model_params mparams = llama_model_default_params();
    mparams.use_extra_bufts = (useExtraBufts == JNI_TRUE);

    const int64_t t_load_start = llama_time_us();
    LOGI("Loading GGUF model (repack=%d): %s", mparams.use_extra_bufts ? 1 : 0, modelPath.c_str());
    g_model = llama_model_load_from_file(modelPath.c_str(), mparams);
    if (!g_model) {
        LOGE("Failed to load GGUF model: %s", modelPath.c_str());
        return JNI_FALSE;
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = std::max(384, static_cast<int>(nCtx));
    cparams.n_batch = 512;
    cparams.n_ubatch = 256;
    cparams.n_threads = std::max(1, static_cast<int>(nThreadsDecode));
    cparams.n_threads_batch = std::max(1, static_cast<int>(nThreadsBatch));
    cparams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;

    g_ctx = llama_init_from_model(g_model, cparams);
    if (!g_ctx) {
        LOGE("Failed to create llama_context");
        unload_locked();
        return JNI_FALSE;
    }

    g_loaded_path = modelPath;
    const int64_t load_ms = (llama_time_us() - t_load_start) / 1000;
    LOGI("GGUF model loaded in %lld ms (n_ctx=%d, threads=%d/%d, repack=%d)",
         (long long) load_ms, cparams.n_ctx, cparams.n_threads, cparams.n_threads_batch, mparams.use_extra_bufts ? 1 : 0);
    return JNI_TRUE;
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_lspledger_app_engine_LocalSlmNative_nativeLoadModel(
    JNIEnv* env,
    jobject thiz,
    jstring jModelPath,
    jint nCtx,
    jint nThreads
) {
    return Java_com_lspledger_app_engine_LocalSlmNative_nativeLoadModelEx(
        env, thiz, jModelPath, nCtx, nThreads, nThreads + 1, JNI_FALSE
    );
}

extern "C"
JNIEXPORT void JNICALL
Java_com_lspledger_app_engine_LocalSlmNative_nativeUnloadModel(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    unload_locked();
    LOGI("GGUF model unloaded");
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_lspledger_app_engine_LocalSlmNative_nativeIsLoaded(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return (g_model != nullptr && g_ctx != nullptr) ? JNI_TRUE : JNI_FALSE;
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_lspledger_app_engine_LocalSlmNative_nativeInferWithPrefixCacheGrammar(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring jPrefix,
    jstring jSuffix,
    jstring jCachePath,
    jstring jGrammar,
    jint maxTokens
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model || !g_ctx) {
        return env->NewStringUTF("");
    }

    const char* prefixChars = env->GetStringUTFChars(jPrefix, nullptr);
    const char* suffixChars = env->GetStringUTFChars(jSuffix, nullptr);
    const char* cacheChars = jCachePath ? env->GetStringUTFChars(jCachePath, nullptr) : nullptr;
    const char* grammarChars = jGrammar ? env->GetStringUTFChars(jGrammar, nullptr) : nullptr;
    if (!prefixChars || !suffixChars) {
        if (prefixChars) env->ReleaseStringUTFChars(jPrefix, prefixChars);
        if (suffixChars) env->ReleaseStringUTFChars(jSuffix, suffixChars);
        if (cacheChars) env->ReleaseStringUTFChars(jCachePath, cacheChars);
        if (grammarChars) env->ReleaseStringUTFChars(jGrammar, grammarChars);
        return env->NewStringUTF("");
    }
    std::string prefix(prefixChars);
    std::string suffix(suffixChars);
    std::string cachePath(cacheChars ? cacheChars : "");
    std::string grammarStr(grammarChars ? grammarChars : "");
    env->ReleaseStringUTFChars(jPrefix, prefixChars);
    env->ReleaseStringUTFChars(jSuffix, suffixChars);
    if (cacheChars) env->ReleaseStringUTFChars(jCachePath, cacheChars);
    if (grammarChars) env->ReleaseStringUTFChars(jGrammar, grammarChars);

    const llama_vocab* vocab = llama_model_get_vocab(g_model);
    if (!vocab) return env->NewStringUTF("");

    llama_memory_t mem = llama_get_memory(g_ctx);
    const int32_t n_ctx = static_cast<int32_t>(llama_n_ctx(g_ctx));
    const int32_t n_gen_max = std::max(8, std::min(256, static_cast<int>(maxTokens)));

    // 1. Reuse in-memory KV cache OR load persisted disk KV snapshot (cuts cold-start prefill by ~100%)
    if (prefix != g_cached_prefix_text || g_cached_prefix_tokens <= 0) {
        llama_memory_clear(mem, false);
        g_cached_prefix_text.clear();
        g_cached_prefix_tokens = 0;

        auto prefix_tokens = tokenize_text(vocab, prefix, true);
        int32_t max_prefix = n_ctx - n_gen_max - 96;
        if (static_cast<int32_t>(prefix_tokens.size()) > max_prefix && max_prefix > 64) {
            prefix_tokens.resize(static_cast<size_t>(max_prefix));
        }
        if (prefix_tokens.empty()) {
            return env->NewStringUTF("");
        }

        bool restored_from_disk = false;
        if (!cachePath.empty()) {
            std::vector<llama_token> disk_tokens(prefix_tokens.size() + 16);
            size_t n_loaded = 0;
            size_t bytes_read = llama_state_seq_load_file(
                g_ctx,
                cachePath.c_str(),
                0,
                disk_tokens.data(),
                disk_tokens.size(),
                &n_loaded
            );
            if (bytes_read > 0 && n_loaded == prefix_tokens.size() &&
                std::equal(prefix_tokens.begin(), prefix_tokens.end(), disk_tokens.begin())) {
                restored_from_disk = true;
                LOGI("KV prefix restored from disk snapshot: %zu tokens (%zu bytes)", n_loaded, bytes_read);
            } else {
                llama_memory_clear(mem, false);
            }
        }

        if (!restored_from_disk) {
            if (!decode_tokens(g_ctx, prefix_tokens)) {
                LOGE("Prefix KV prefill failed");
                return env->NewStringUTF("");
            }
            if (!cachePath.empty()) {
                size_t saved = llama_state_seq_save_file(
                    g_ctx,
                    cachePath.c_str(),
                    0,
                    prefix_tokens.data(),
                    prefix_tokens.size()
                );
                if (saved > 0) {
                    LOGI("KV prefix snapshot saved to disk: %zu tokens (%zu bytes)", prefix_tokens.size(), saved);
                }
            }
        }

        g_cached_prefix_text = prefix;
        g_cached_prefix_tokens = static_cast<int32_t>(prefix_tokens.size());
    } else {
        // Drop only the previous bill's suffix + generated tokens
        llama_memory_seq_rm(mem, 0, g_cached_prefix_tokens, -1);
    }

    // 2. Prefill only the short bill suffix (~20-45 tokens)
    auto suffix_tokens = tokenize_text(vocab, suffix, false);
    int32_t avail_suffix = n_ctx - g_cached_prefix_tokens - n_gen_max - 4;
    if (avail_suffix <= 8) {
        llama_memory_clear(mem, false);
        g_cached_prefix_text.clear();
        g_cached_prefix_tokens = 0;
        return env->NewStringUTF("");
    }
    if (static_cast<int32_t>(suffix_tokens.size()) > avail_suffix) {
        suffix_tokens.resize(static_cast<size_t>(avail_suffix));
    }
    if (suffix_tokens.empty() || !decode_tokens(g_ctx, suffix_tokens)) {
        LOGE("Suffix decode failed");
        llama_memory_seq_rm(mem, 0, g_cached_prefix_tokens, -1);
        return env->NewStringUTF("");
    }

    // 3. Constrained GBNF grammar + greedy decoding with immediate newline early-stop (~8-14 tokens)
    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    llama_sampler* smpl = llama_sampler_chain_init(sparams);
    if (!grammarStr.empty()) {
        llama_sampler* grm = llama_sampler_init_grammar(vocab, grammarStr.c_str(), "root");
        if (grm != nullptr) {
            llama_sampler_chain_add(smpl, grm);
        } else {
            LOGW("Failed to initialize GBNF grammar sampler; falling back to unconstrained greedy");
        }
    }
    llama_sampler_chain_add(smpl, llama_sampler_init_greedy());

    std::string output;
    output.reserve(64);

    const bool expect_think =
        (suffix.find("<think>") != std::string::npos) &&
        (suffix.find("</think>") == std::string::npos);

    for (int32_t i = 0; i < n_gen_max; ++i) {
        llama_token new_token = llama_sampler_sample(smpl, g_ctx, -1);
        if (llama_vocab_is_eog(vocab, new_token)) {
            break;
        }

        char buf[128];
        int32_t n = llama_token_to_piece(vocab, new_token, buf, sizeof(buf), 0, false);
        if (n > 0) {
            output.append(buf, static_cast<size_t>(n));
        }

        // Stop as soon as the single-line pipe output completes (respecting <think>...</think> blocks)
        if (expect_think || output.find("<think>") != std::string::npos) {
            size_t think_close = output.find("</think>");
            if (think_close != std::string::npos) {
                size_t after = think_close + 8;
                while (after < output.size() && (output[after] == '\n' || output[after] == '\r' || output[after] == ' ')) {
                    after++;
                }
                if (output.size() >= after + 4 && output.find('\n', after) != std::string::npos) {
                    break;
                }
            }
        } else if (output.size() >= 4 && output.find('\n') != std::string::npos) {
            break;
        }

        llama_batch next_batch = llama_batch_get_one(&new_token, 1);
        if (llama_decode(g_ctx, next_batch) != 0) {
            LOGE("Token generation failed at step %d", i);
            break;
        }
    }

    llama_sampler_free(smpl);
    std::string clean = sanitize_utf8(output);
    return env->NewStringUTF(clean.c_str());
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_lspledger_app_engine_LocalSlmNative_nativeInferWithPrefixCache(
    JNIEnv* env,
    jobject thiz,
    jstring jPrefix,
    jstring jSuffix,
    jstring jCachePath,
    jint maxTokens
) {
    jstring empty = env->NewStringUTF("");
    jstring res = Java_com_lspledger_app_engine_LocalSlmNative_nativeInferWithPrefixCacheGrammar(
        env, thiz, jPrefix, jSuffix, jCachePath, empty, maxTokens
    );
    env->DeleteLocalRef(empty);
    return res;
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_lspledger_app_engine_LocalSlmNative_nativeInferWithPrefix(
    JNIEnv* env,
    jobject thiz,
    jstring jPrefix,
    jstring jSuffix,
    jint maxTokens
) {
    jstring empty = env->NewStringUTF("");
    jstring res = Java_com_lspledger_app_engine_LocalSlmNative_nativeInferWithPrefixCache(
        env, thiz, jPrefix, jSuffix, empty, maxTokens
    );
    env->DeleteLocalRef(empty);
    return res;
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_lspledger_app_engine_LocalSlmNative_nativeInfer(
    JNIEnv* env,
    jobject thiz,
    jstring jPrompt,
    jint maxTokens
) {
    jstring empty = env->NewStringUTF("");
    jstring res = Java_com_lspledger_app_engine_LocalSlmNative_nativeInferWithPrefix(env, thiz, empty, jPrompt, maxTokens);
    env->DeleteLocalRef(empty);
    return res;
}
