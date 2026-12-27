#include <android/log.h>
#include <jni.h>
#include <algorithm>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"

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
}

// Sanitize UTF-8 before passing to JNI NewStringUTF so partial multi-byte chars never crash JNI.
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

bool has_complete_json_object(const std::string& s) {
    int depth = 0;
    bool in_string = false;
    bool escaped = false;
    bool saw_open = false;
    for (char ch : s) {
        if (in_string) {
            if (escaped) {
                escaped = false;
            } else if (ch == '\\') {
                escaped = true;
            } else if (ch == '"') {
                in_string = false;
            }
            continue;
        }
        if (ch == '"') {
            in_string = true;
        } else if (ch == '{') {
            depth++;
            saw_open = true;
        } else if (ch == '}') {
            depth--;
            if (saw_open && depth == 0) {
                return true;
            }
        }
    }
    return false;
}

}  // namespace

extern "C"
JNIEXPORT jboolean JNICALL
Java_com_lspledger_app_engine_LocalSlmNative_nativeLoadModel(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring jModelPath,
    jint nCtx,
    jint nThreads
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_backend_initialized) {
        llama_log_set(quiet_log_callback, nullptr);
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

    LOGI("Loading GGUF model: %s", modelPath.c_str());
    g_model = llama_model_load_from_file(modelPath.c_str(), mparams);
    if (!g_model) {
        LOGE("Failed to load GGUF model: %s", modelPath.c_str());
        return JNI_FALSE;
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = std::max(512, static_cast<int>(nCtx));
    cparams.n_batch = 512;
    cparams.n_ubatch = 256;
    cparams.n_threads = std::max(1, static_cast<int>(nThreads));
    cparams.n_threads_batch = std::max(1, static_cast<int>(nThreads));

    g_ctx = llama_init_from_model(g_model, cparams);
    if (!g_ctx) {
        LOGE("Failed to create llama_context");
        unload_locked();
        return JNI_FALSE;
    }

    g_loaded_path = modelPath;
    LOGI("GGUF model loaded successfully (n_ctx=%d, threads=%d)", cparams.n_ctx, cparams.n_threads);
    return JNI_TRUE;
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
Java_com_lspledger_app_engine_LocalSlmNative_nativeInfer(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring jPrompt,
    jint maxTokens
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model || !g_ctx) {
        return env->NewStringUTF("");
    }

    const char* promptChars = env->GetStringUTFChars(jPrompt, nullptr);
    if (!promptChars) return env->NewStringUTF("");
    std::string prompt(promptChars);
    env->ReleaseStringUTFChars(jPrompt, promptChars);

    const llama_vocab* vocab = llama_model_get_vocab(g_model);
    if (!vocab) {
        return env->NewStringUTF("");
    }

    // Clear KV cache for stateless single-shot bill parsing
    llama_memory_clear(llama_get_memory(g_ctx), false);

    // Tokenize prompt (parse_special=true so Qwen ChatML <|im_start|> tags work natively)
    int32_t n_prompt = -llama_tokenize(
        vocab,
        prompt.c_str(),
        static_cast<int32_t>(prompt.size()),
        nullptr,
        0,
        true,
        true
    );
    if (n_prompt <= 0) {
        return env->NewStringUTF("");
    }

    const int32_t n_ctx = static_cast<int32_t>(llama_n_ctx(g_ctx));
    const int32_t limit_prompt = std::max(64, n_ctx - std::max(32, static_cast<int>(maxTokens)) - 8);
    std::vector<llama_token> tokens(static_cast<size_t>(n_prompt));
    int32_t actual = llama_tokenize(
        vocab,
        prompt.c_str(),
        static_cast<int32_t>(prompt.size()),
        tokens.data(),
        static_cast<int32_t>(tokens.size()),
        true,
        true
    );
    if (actual <= 0) {
        return env->NewStringUTF("");
    }
    if (actual > limit_prompt) {
        actual = limit_prompt;
        tokens.resize(static_cast<size_t>(actual));
    }

    // Decode prompt in 512-token chunks
    const int32_t chunk_size = 512;
    for (int32_t pos = 0; pos < actual; pos += chunk_size) {
        int32_t n_eval = std::min(chunk_size, actual - pos);
        llama_batch batch = llama_batch_get_one(tokens.data() + pos, n_eval);
        if (llama_decode(g_ctx, batch) != 0) {
            LOGE("llama_decode failed during prompt prefill");
            return env->NewStringUTF("");
        }
    }

    // Deterministic greedy sampler for structured JSON output
    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    llama_sampler* smpl = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(smpl, llama_sampler_init_greedy());

    std::string output;
    output.reserve(256);
    const int32_t n_gen_max = std::max(16, std::min(256, static_cast<int>(maxTokens)));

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

        // Fast early stop as soon as one complete JSON object is produced
        if (has_complete_json_object(output)) {
            break;
        }

        llama_batch next_batch = llama_batch_get_one(&new_token, 1);
        if (llama_decode(g_ctx, next_batch) != 0) {
            LOGE("llama_decode failed during token generation at step %d", i);
            break;
        }
    }

    llama_sampler_free(smpl);
    std::string clean = sanitize_utf8(output);
    return env->NewStringUTF(clean.c_str());
}
