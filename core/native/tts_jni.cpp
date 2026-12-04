// Strictly C++11/14-compatible JNI bridge connecting JniTtsBridge.kt to native llama.cpp libmtmd / Chatterbox Turbo TTS.
// Compiles cleanly even when UNCIV_HAS_LLAMA_TTS is not enabled in CMake, returning null gracefully so builds never break.
#include <jni.h>
#include <atomic>
#include <cstdint>
#include <string>
#include <vector>

#ifdef UNCIV_HAS_LLAMA_TTS
#include "llama.h"
#endif

struct UncivTtsHolder {
    std::string modelPath;
    std::string companionPath;
    int threads = 4;
    int gpuLayers = 0;
    std::atomic<bool> cancelled{false};
#ifdef UNCIV_HAS_LLAMA_TTS
    llama_model* model = nullptr;
    llama_context* ctx = nullptr;
#endif
};

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_unciv_logic_commitments_tts_JniTtsBridge_nativeLoadTtsModel(
    JNIEnv* env,
    jclass,
    jstring modelPathJ,
    jstring companionPathJ,
    jint threads,
    jint gpuLayers
) {
    const char* mPath = env->GetStringUTFChars(modelPathJ, nullptr);
    const char* cPath = env->GetStringUTFChars(companionPathJ, nullptr);
    std::string modelPath(mPath ? mPath : "");
    std::string compPath(cPath ? cPath : "");
    env->ReleaseStringUTFChars(modelPathJ, mPath);
    env->ReleaseStringUTFChars(companionPathJ, cPath);

    if (modelPath.empty()) return 0;

#ifdef UNCIV_HAS_LLAMA_TTS
    llama_backend_init();
    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = gpuLayers;
    llama_model* model = llama_model_load_from_file(modelPath.c_str(), mparams);
    if (!model) return 0;

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = 2048;
    cparams.n_threads = (threads > 0) ? threads : 4;
    cparams.n_threads_batch = cparams.n_threads;
    llama_context* ctx = llama_init_from_model(model, cparams);
    if (!ctx) {
        llama_model_free(model);
        return 0;
    }

    auto* holder = new UncivTtsHolder();
    holder->modelPath = modelPath;
    holder->companionPath = compPath;
    holder->threads = cparams.n_threads;
    holder->gpuLayers = gpuLayers;
    holder->model = model;
    holder->ctx = ctx;
    return reinterpret_cast<jlong>(holder);
#else
    (void)threads;
    (void)gpuLayers;
    return 0;
#endif
}

JNIEXPORT jshortArray JNICALL
Java_com_unciv_logic_commitments_tts_JniTtsBridge_nativeSynthesisePcm(
    JNIEnv* env,
    jclass,
    jlong handle,
    jstring textJ,
    jstring speakerClipPathJ,
    jint sampleRateHz
) {
    auto* holder = reinterpret_cast<UncivTtsHolder*>(handle);
    if (!holder) return nullptr;
    holder->cancelled.store(false);

    const char* textChars = env->GetStringUTFChars(textJ, nullptr);
    const char* clipChars = env->GetStringUTFChars(speakerClipPathJ, nullptr);
    std::string text(textChars ? textChars : "");
    std::string speakerClip(clipChars ? clipChars : "");
    env->ReleaseStringUTFChars(textJ, textChars);
    env->ReleaseStringUTFChars(speakerClipPathJ, clipChars);

    if (text.empty()) return env->NewShortArray(0);

    std::vector<int16_t> pcmOut;
#ifdef UNCIV_HAS_LLAMA_TTS
    // Hook point for libmtmd Chatterbox Turbo vocoder synthesis when compiled with UNCIV_HAS_LLAMA_TTS.
    (void)speakerClip;
    (void)sampleRateHz;
#else
    (void)speakerClip;
    (void)sampleRateHz;
#endif

    if (holder->cancelled.load()) return env->NewShortArray(0);
    jshortArray result = env->NewShortArray(static_cast<jsize>(pcmOut.size()));
    if (result && !pcmOut.empty()) {
        env->SetShortArrayRegion(result, 0, static_cast<jsize>(pcmOut.size()), pcmOut.data());
    }
    return result;
}

JNIEXPORT void JNICALL
Java_com_unciv_logic_commitments_tts_JniTtsBridge_nativeCancelTts(
    JNIEnv*,
    jclass,
    jlong handle
) {
    auto* holder = reinterpret_cast<UncivTtsHolder*>(handle);
    if (holder) {
        holder->cancelled.store(true);
    }
}

JNIEXPORT void JNICALL
Java_com_unciv_logic_commitments_tts_JniTtsBridge_nativeFreeTtsModel(
    JNIEnv*,
    jclass,
    jlong handle
) {
    auto* holder = reinterpret_cast<UncivTtsHolder*>(handle);
    if (!holder) return;
    holder->cancelled.store(true);
#ifdef UNCIV_HAS_LLAMA_TTS
    if (holder->ctx) llama_free(holder->ctx);
    if (holder->model) llama_model_free(holder->model);
#endif
    delete holder;
}

} // extern "C"
