// High-speed JNI bridge connecting JniLlamaCppBridge.kt to llama.cpp on Android (arm64-v8a), iOS (arm64), and Desktop.
// v1.3.4:
// 1. Persistent llama_context across turns + big.LITTLE performance-core detection (separate decode & batch-prefill thread counts)
// 2. nativePrePrefill() warms the KV cache with the leader's system prompt on chat open so message #1 is as fast as message #3
// 3. nativeGetChatTemplate() via llama_model_chat_template() so any custom GGUF auto-selects its native prompt format
// 4. Sampler-level -INFINITY logit bias on thinking tokens (<|channel>, <think>, <|think|>, <|thought|>) when thinking is off
// 5. Safe KV prefix reuse via llama_memory_seq_rm on full-attention models, clean reset on hybrid/iSWA
// 6. UTF-8-safe live token streaming back to Kotlin via LlmTokenSink.onToken(String)
#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstring>
#include <fstream>
#include <string>
#include <thread>
#include <utility>
#include <vector>
#include "llama.h"

struct UncivLlamaHolder {
    llama_model* model = nullptr;
    llama_context* ctx = nullptr;
    int contextSize = 2048;
    int nThreadsDecode = 4;
    int nThreadsBatch = 6;
    std::vector<llama_token> cachedTokens;
};

static int clampInt(int v, int lo, int hi) {
    return std::min(std::max(v, lo), hi);
}

// C++11/14-compatible Flash Attention setter across newer (flash_attn_type) and older (flash_attn) llama.cpp headers.
template <typename T>
static auto enableFlashAttentionImpl(T& p, int) -> decltype(p.flash_attn_type, void()) {
    p.flash_attn_type = static_cast<decltype(p.flash_attn_type)>(1); // LLAMA_FLASH_ATTN_TYPE_ENABLED
}
template <typename T>
static auto enableFlashAttentionImpl(T& p, long) -> decltype(p.flash_attn, void()) {
    p.flash_attn = true;
}
template <typename T>
static void enableFlashAttentionImpl(T&, ...) {}

static std::pair<int, int> computeOptimalThreadCounts() {
    unsigned int hw = std::thread::hardware_concurrency();
    if (hw <= 4) {
        int t = std::max(2, static_cast<int>(hw));
        return std::make_pair(t, t);
    }

    std::vector<long long> freqs;
    freqs.reserve(hw);
    for (unsigned int i = 0; i < hw && i < 32; ++i) {
        long long val = 0;
        std::ifstream cap("/sys/devices/system/cpu/cpu" + std::to_string(i) + "/cpu_capacity");
        if (cap >> val && val > 0) {
            freqs.push_back(val);
            continue;
        }
        std::ifstream freq("/sys/devices/system/cpu/cpu" + std::to_string(i) + "/cpufreq/cpuinfo_max_freq");
        if (freq >> val && val > 0) {
            freqs.push_back(val);
        }
    }

    int decodeThreads = 4;
    int batchThreads = std::min(static_cast<int>(hw) - 1, 8);

    if (freqs.size() >= 4) {
        long long maxVal = *std::max_element(freqs.begin(), freqs.end());
        int perfCores = 0;
        for (size_t i = 0; i < freqs.size(); ++i) {
            if (freqs[i] * 10 >= maxVal * 7) ++perfCores;
        }
        if (perfCores >= 2) {
            decodeThreads = clampInt(perfCores, 2, 6);
        } else {
            decodeThreads = clampInt(static_cast<int>(hw) / 2, 4, 6);
        }
        batchThreads = clampInt(static_cast<int>(hw) - 1, decodeThreads, 8);
    } else {
        decodeThreads = (hw >= 8) ? 6 : static_cast<int>(hw);
        batchThreads = clampInt(static_cast<int>(hw) - 1, decodeThreads, 8);
    }
    return std::make_pair(decodeThreads, batchThreads);
}

static bool hasStopMarker(const std::string& out, size_t& cutPos) {
    static const char* markers[] = {
        "<turn|>",
        "<|turn>",
        "<|im_end|>",
        "<end_of_turn>",
        "<|eot_id|>",
        "<|end|>",
        "<|endoftext|>",
        "</s>",
        "<|tool_call_start|>",
        "\nUser:",
        "\nPlayer:",
        "\nHuman:",
        nullptr
    };
    for (int i = 0; markers[i] != nullptr; ++i) {
        size_t pos = out.find(markers[i]);
        if (pos != std::string::npos) {
            cutPos = pos;
            return true;
        }
    }
    return false;
}

static std::string stripChannelBlocks(const std::string& raw) {
    std::string s = raw;
    while (true) {
        size_t start = s.find("<|channel>");
        if (start == std::string::npos) break;
        size_t end = s.find("<channel|>", start);
        if (end != std::string::npos) {
            s.erase(start, (end + 10) - start);
        } else {
            s.erase(start);
            break;
        }
    }
    size_t strayEnd = s.find("<channel|>");
    if (strayEnd != std::string::npos) {
        s.erase(0, strayEnd + 10);
    }
    while (true) {
        size_t start = s.find("<think>");
        if (start == std::string::npos) break;
        size_t end = s.find("</think>", start);
        if (end != std::string::npos) {
            s.erase(start, (end + 8) - start);
        } else {
            s.erase(start);
            break;
        }
    }
    size_t strayThinkEnd = s.find("</think>");
    if (strayThinkEnd != std::string::npos) {
        s.erase(0, strayThinkEnd + 8);
    }
    return s;
}

static std::string extractValidUtf8Prefix(std::string& pending) {
    size_t i = 0;
    const size_t n = pending.size();
    std::string valid;
    valid.reserve(n);
    while (i < n) {
        unsigned char c = static_cast<unsigned char>(pending[i]);
        if (c < 0x80) {
            if (c != 0) valid.push_back(static_cast<char>(c));
            i += 1;
        } else if ((c & 0xE0) == 0xC0) {
            if (i + 2 > n) break;
            unsigned char c1 = static_cast<unsigned char>(pending[i + 1]);
            if ((c1 & 0xC0) == 0x80) {
                valid.append(pending, i, 2);
                i += 2;
            } else {
                i += 1;
            }
        } else if ((c & 0xF0) == 0xE0) {
            if (i + 3 > n) break;
            unsigned char c1 = static_cast<unsigned char>(pending[i + 1]);
            unsigned char c2 = static_cast<unsigned char>(pending[i + 2]);
            if ((c1 & 0xC0) == 0x80 && (c2 & 0xC0) == 0x80) {
                valid.append(pending, i, 3);
                i += 3;
            } else {
                i += 1;
            }
        } else if ((c & 0xF8) == 0xF0) {
            if (i + 4 > n) break;
            unsigned char c1 = static_cast<unsigned char>(pending[i + 1]);
            unsigned char c2 = static_cast<unsigned char>(pending[i + 2]);
            unsigned char c3 = static_cast<unsigned char>(pending[i + 3]);
            if ((c1 & 0xC0) == 0x80 && (c2 & 0xC0) == 0x80 && (c3 & 0xC0) == 0x80) {
                valid.append(pending, i, 4);
                i += 4;
            } else {
                i += 1;
            }
        } else {
            i += 1;
        }
    }
    pending.erase(0, i);
    return valid;
}

static std::string sanitizeUtf8(const std::string& input) {
    std::string copy = input;
    return extractValidUtf8Prefix(copy);
}

static jstring generateInternal(
    JNIEnv* env,
    jlong handle,
    jstring promptJ,
    jint maxTokens,
    jfloat temperature,
    jboolean suppressThoughtChannel,
    jboolean allowPrefixReuse,
    jobject streamSink
) {
    auto* holder = reinterpret_cast<UncivLlamaHolder*>(handle);
    if (!holder || !holder->model || !holder->ctx) return env->NewStringUTF("");

    const char* promptChars = env->GetStringUTFChars(promptJ, nullptr);
    std::string prompt(promptChars);
    env->ReleaseStringUTFChars(promptJ, promptChars);

    const llama_vocab* vocab = llama_model_get_vocab(holder->model);
    const int n_prompt = -llama_tokenize(vocab, prompt.c_str(), prompt.size(), nullptr, 0, true, true);
    if (n_prompt <= 0) return env->NewStringUTF("");

    std::vector<llama_token> tokens(n_prompt);
    if (llama_tokenize(vocab, prompt.c_str(), prompt.size(), tokens.data(), tokens.size(), true, true) < 0) {
        return env->NewStringUTF("");
    }

    const int tokenCap = (maxTokens > 0 && maxTokens <= 320) ? maxTokens : 120;
    if (static_cast<int>(tokens.size()) + tokenCap + 16 > holder->contextSize) {
        int maxPromptTokens = std::max(128, holder->contextSize - tokenCap - 16);
        if (static_cast<int>(tokens.size()) > maxPromptTokens) {
            tokens.resize(maxPromptTokens);
        }
    }

    llama_context* ctx = holder->ctx;
    llama_memory_t mem = llama_get_memory(ctx);

    size_t commonPrefix = 0;
    if (allowPrefixReuse && !holder->cachedTokens.empty()) {
        const size_t limit = std::min(holder->cachedTokens.size(), tokens.size());
        while (commonPrefix < limit && holder->cachedTokens[commonPrefix] == tokens[commonPrefix]) {
            ++commonPrefix;
        }
        if (commonPrefix == tokens.size() && commonPrefix > 0) {
            --commonPrefix;
        }
    }

    if (commonPrefix > 0) {
        bool removed = llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(commonPrefix), -1);
        if (!removed) {
            llama_memory_clear(mem, true);
            holder->cachedTokens.clear();
            commonPrefix = 0;
        }
    } else {
        llama_memory_clear(mem, true);
        holder->cachedTokens.clear();
    }

    const int32_t suffixLen = static_cast<int32_t>(tokens.size() - commonPrefix);
    llama_batch promptBatch = llama_batch_get_one(tokens.data() + commonPrefix, suffixLen);
    if (llama_decode(ctx, promptBatch) != 0) {
        llama_memory_clear(mem, true);
        holder->cachedTokens.clear();
        llama_batch fullBatch = llama_batch_get_one(tokens.data(), static_cast<int32_t>(tokens.size()));
        if (llama_decode(ctx, fullBatch) != 0) {
            return env->NewStringUTF("");
        }
    }

    if (allowPrefixReuse) {
        holder->cachedTokens = tokens;
    }

    auto sparams = llama_sampler_chain_default_params();
    llama_sampler* smpl = llama_sampler_chain_init(sparams);

    std::vector<llama_logit_bias> biases;
    if (suppressThoughtChannel) {
        static const char* thoughtTokens[] = { "<|channel>", "<think>", "<|think|>", "<|thought|>", nullptr };
        for (int t = 0; thoughtTokens[t] != nullptr; ++t) {
            llama_token tokBuf[8];
            int n = llama_tokenize(vocab, thoughtTokens[t], std::strlen(thoughtTokens[t]), tokBuf, 8, false, true);
            if (n == 1) {
                biases.push_back(llama_logit_bias{ tokBuf[0], -INFINITY });
            }
        }
    }
    if (!biases.empty()) {
        llama_sampler_chain_add(smpl, llama_sampler_init_logit_bias(
            llama_vocab_n_tokens(vocab),
            static_cast<int32_t>(biases.size()),
            biases.data()
        ));
    }

    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 64, 1.12f, 0.0f, 0.0f));
    if (temperature <= 0.05f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.92f, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }

    jmethodID onTokenMethod = nullptr;
    if (streamSink != nullptr) {
        jclass sinkClass = env->GetObjectClass(streamSink);
        if (sinkClass != nullptr) {
            onTokenMethod = env->GetMethodID(sinkClass, "onToken", "(Ljava/lang/String;)V");
            env->DeleteLocalRef(sinkClass);
        }
    }

    std::string out;
    out.reserve(512);
    std::string pendingUtf8;
    pendingUtf8.reserve(64);

    for (int i = 0; i < tokenCap; ++i) {
        llama_token id = llama_sampler_sample(smpl, ctx, -1);
        if (llama_vocab_is_eog(vocab, id)) break;

        char buf[256];
        int n = llama_token_to_piece(vocab, id, buf, sizeof(buf), 0, true);
        if (n > 0) {
            out.append(buf, n);
            if (onTokenMethod != nullptr) {
                pendingUtf8.append(buf, n);
                std::string chunk = extractValidUtf8Prefix(pendingUtf8);
                if (!chunk.empty() && chunk.find('<') == std::string::npos) {
                    jstring chunkJ = env->NewStringUTF(chunk.c_str());
                    if (chunkJ != nullptr) {
                        env->CallVoidMethod(streamSink, onTokenMethod, chunkJ);
                        env->DeleteLocalRef(chunkJ);
                    }
                    if (env->ExceptionCheck()) {
                        env->ExceptionClear();
                        onTokenMethod = nullptr;
                    }
                }
            }
        }

        size_t cutPos = std::string::npos;
        if (hasStopMarker(out, cutPos)) {
            out.erase(cutPos);
            break;
        }

        if (allowPrefixReuse) {
            holder->cachedTokens.push_back(id);
        }

        llama_batch nextBatch = llama_batch_get_one(&id, 1);
        if (llama_decode(ctx, nextBatch) != 0) break;
    }

    llama_sampler_free(smpl);
    std::string cleaned = sanitizeUtf8(stripChannelBlocks(out));
    return env->NewStringUTF(cleaned.c_str());
}

extern "C" {

static jlong loadModelInternal(
    JNIEnv* env,
    jstring modelPathJ,
    jint contextSize,
    jint gpuLayers,
    jint requestedDecodeThreads,
    jboolean quantizeKv
) {
    llama_backend_init();
    const char* path = env->GetStringUTFChars(modelPathJ, nullptr);
    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = gpuLayers;
    llama_model* model = llama_model_load_from_file(path, mparams);
    env->ReleaseStringUTFChars(modelPathJ, path);
    if (!model) return 0;

    int ctxLen = contextSize > 0 ? clampInt(contextSize, 512, 8192) : 2048;
    std::pair<int, int> autoThreads = computeOptimalThreadCounts();
    int decodeThreads = (requestedDecodeThreads > 0)
        ? clampInt(requestedDecodeThreads, 1, 16)
        : autoThreads.first;
    int batchThreads = std::max(decodeThreads, autoThreads.second);

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = ctxLen;
    cparams.n_batch = ctxLen;
    cparams.n_ubatch = 512;
    cparams.n_threads = decodeThreads;
    cparams.n_threads_batch = batchThreads;

    llama_context* ctx = nullptr;
    if (quantizeKv == JNI_TRUE) {
        llama_context_params qparams = cparams;
        qparams.type_k = GGML_TYPE_Q8_0;
        qparams.type_v = GGML_TYPE_Q8_0;
        enableFlashAttentionImpl(qparams, 0);
        ctx = llama_init_from_model(model, qparams);
    }
    if (!ctx) {
        ctx = llama_init_from_model(model, cparams);
    }
    if (!ctx) {
        llama_model_free(model);
        return 0;
    }
    return reinterpret_cast<jlong>(new UncivLlamaHolder{model, ctx, ctxLen, decodeThreads, batchThreads, {}});
}

JNIEXPORT jlong JNICALL
Java_com_unciv_logic_commitments_llm_JniLlamaCppBridge_nativeLoadModel(
    JNIEnv* env, jclass, jstring modelPathJ, jint contextSize, jint gpuLayers
) {
    return loadModelInternal(env, modelPathJ, contextSize, gpuLayers, 0, JNI_FALSE);
}

JNIEXPORT jlong JNICALL
Java_com_unciv_logic_commitments_llm_JniLlamaCppBridge_nativeLoadModelConfigured(
    JNIEnv* env,
    jclass,
    jstring modelPathJ,
    jint contextSize,
    jint gpuLayers,
    jint decodeThreads,
    jboolean quantizeKv
) {
    return loadModelInternal(env, modelPathJ, contextSize, gpuLayers, decodeThreads, quantizeKv);
}

JNIEXPORT jstring JNICALL
Java_com_unciv_logic_commitments_llm_JniLlamaCppBridge_nativeGetChatTemplate(
    JNIEnv* env, jclass, jlong handle
) {
    auto* holder = reinterpret_cast<UncivLlamaHolder*>(handle);
    if (!holder || !holder->model) return env->NewStringUTF("");
    const char* tmpl = llama_model_chat_template(holder->model, nullptr);
    if (!tmpl) return env->NewStringUTF("");
    std::string clean = sanitizeUtf8(std::string(tmpl));
    return env->NewStringUTF(clean.c_str());
}

JNIEXPORT void JNICALL
Java_com_unciv_logic_commitments_llm_JniLlamaCppBridge_nativePrePrefill(
    JNIEnv* env, jclass, jlong handle, jstring promptPrefixJ
) {
    auto* holder = reinterpret_cast<UncivLlamaHolder*>(handle);
    if (!holder || !holder->model || !holder->ctx) return;

    const char* chars = env->GetStringUTFChars(promptPrefixJ, nullptr);
    std::string prefix(chars);
    env->ReleaseStringUTFChars(promptPrefixJ, chars);
    if (prefix.empty()) return;

    const llama_vocab* vocab = llama_model_get_vocab(holder->model);
    const int n_tok = -llama_tokenize(vocab, prefix.c_str(), prefix.size(), nullptr, 0, true, true);
    if (n_tok <= 0) return;

    std::vector<llama_token> tokens(n_tok);
    if (llama_tokenize(vocab, prefix.c_str(), prefix.size(), tokens.data(), tokens.size(), true, true) < 0) return;
    int maxPrefix = std::max(128, holder->contextSize - 256);
    if (static_cast<int>(tokens.size()) > maxPrefix) tokens.resize(maxPrefix);

    if (holder->cachedTokens.size() >= tokens.size() &&
        std::equal(tokens.begin(), tokens.end(), holder->cachedTokens.begin())) {
        return;
    }

    llama_context* ctx = holder->ctx;
    llama_memory_t mem = llama_get_memory(ctx);
    llama_memory_clear(mem, true);
    holder->cachedTokens.clear();

    llama_batch batch = llama_batch_get_one(tokens.data(), static_cast<int32_t>(tokens.size()));
    if (llama_decode(ctx, batch) == 0) {
        holder->cachedTokens = std::move(tokens);
    }
}

JNIEXPORT void JNICALL
Java_com_unciv_logic_commitments_llm_JniLlamaCppBridge_nativeFreeModel(
    JNIEnv*, jclass, jlong handle
) {
    auto* holder = reinterpret_cast<UncivLlamaHolder*>(handle);
    if (!holder) return;
    if (holder->ctx) llama_free(holder->ctx);
    if (holder->model) llama_model_free(holder->model);
    delete holder;
}

JNIEXPORT jstring JNICALL
Java_com_unciv_logic_commitments_llm_JniLlamaCppBridge_nativeGenerate(
    JNIEnv* env, jclass, jlong handle, jstring promptJ, jint maxTokens, jfloat temperature
) {
    return generateInternal(env, handle, promptJ, maxTokens, temperature, JNI_TRUE, JNI_FALSE, nullptr);
}

JNIEXPORT jstring JNICALL
Java_com_unciv_logic_commitments_llm_JniLlamaCppBridge_nativeGenerateStream(
    JNIEnv* env,
    jclass,
    jlong handle,
    jstring promptJ,
    jint maxTokens,
    jfloat temperature,
    jboolean suppressThoughtChannel,
    jboolean allowPrefixReuse,
    jobject streamSink
) {
    return generateInternal(env, handle, promptJ, maxTokens, temperature, suppressThoughtChannel, allowPrefixReuse, streamSink);
}

} // extern "C"
