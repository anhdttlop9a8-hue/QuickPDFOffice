#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <string>
#include <vector>
#include "whisper.h"
#include "ggml.h"

#define LOG_TAG "QuickPDF_Whisper"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static std::atomic<bool> g_abort_flag(false);

struct ProgressCtx {
    JNIEnv *env;
    jobject callback;
    jmethodID onProgressMethod;
};

static void on_whisper_progress(struct whisper_context *, struct whisper_state *, int progress, void *user_data) {
    auto *pc = static_cast<ProgressCtx *>(user_data);
    if (pc && pc->env && pc->callback && pc->onProgressMethod) {
        pc->env->CallVoidMethod(pc->callback, pc->onProgressMethod, (jint) progress);
        if (pc->env->ExceptionCheck()) {
            pc->env->ExceptionClear();
        }
    }
}

static bool on_whisper_abort(void *) {
    return g_abort_flag.load();
}

static std::string json_escape(const char *raw) {
    if (!raw) return "";
    std::string out;
    for (const unsigned char *p = reinterpret_cast<const unsigned char *>(raw); *p; ++p) {
        unsigned char c = *p;
        if (c == '"') out += "\\\"";
        else if (c == '\\') out += "\\\\";
        else if (c == '\n') out += "\\n";
        else if (c == '\r') out += "\\r";
        else if (c == '\t') out += "\\t";
        else if (c < 0x20) out += ' ';
        else out.push_back(static_cast<char>(c));
    }
    return out;
}

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_tuananh_quickpdf_engine_WhisperNative_initContext(
        JNIEnv *env, jclass, jstring modelPathStr) {
    if (!modelPathStr) return 0;
    const char *path = env->GetStringUTFChars(modelPathStr, nullptr);
    LOGI("Loading Whisper GGML model: %s", path);
    struct whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    struct whisper_context *ctx = whisper_init_from_file_with_params(path, cparams);
    env->ReleaseStringUTFChars(modelPathStr, path);
    if (!ctx) {
        LOGE("Failed to initialize whisper context");
        return 0;
    }
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT void JNICALL
Java_com_tuananh_quickpdf_engine_WhisperNative_freeContext(
        JNIEnv *, jclass, jlong ctxPtr) {
    auto *ctx = reinterpret_cast<struct whisper_context *>(ctxPtr);
    if (ctx) {
        whisper_free(ctx);
    }
}

JNIEXPORT void JNICALL
Java_com_tuananh_quickpdf_engine_WhisperNative_requestAbort(
        JNIEnv *, jclass) {
    g_abort_flag.store(true);
}

JNIEXPORT jstring JNICALL
Java_com_tuananh_quickpdf_engine_WhisperNative_transcribe(
        JNIEnv *env,
        jclass,
        jlong ctxPtr,
        jfloatArray audioSamples,
        jstring langStr,
        jstring initialPromptStr,
        jint numThreads,
        jboolean highAccuracy,
        jobject progressCallback) {

    auto *ctx = reinterpret_cast<struct whisper_context *>(ctxPtr);
    if (!ctx || !audioSamples) {
        return env->NewStringUTF("[]");
    }

    g_abort_flag.store(false);

    jsize nSamples = env->GetArrayLength(audioSamples);
    jfloat *samples = env->GetFloatArrayElements(audioSamples, nullptr);

    std::string lang;
    if (langStr) {
        const char *l = env->GetStringUTFChars(langStr, nullptr);
        if (l) lang = l;
        env->ReleaseStringUTFChars(langStr, l);
    }

    std::string prompt;
    if (initialPromptStr) {
        const char *p = env->GetStringUTFChars(initialPromptStr, nullptr);
        if (p) prompt = p;
        env->ReleaseStringUTFChars(initialPromptStr, p);
    }

    // High-accuracy decoding configuration (beam search / best-of + anti-hallucination thresholds)
    enum whisper_sampling_strategy strategy = highAccuracy
            ? WHISPER_SAMPLING_BEAM_SEARCH
            : WHISPER_SAMPLING_GREEDY;

    struct whisper_full_params params = whisper_full_default_params(strategy);
    params.n_threads = numThreads > 0 ? numThreads : 4;
    params.translate = false;
    params.print_realtime = false;
    params.print_progress = false;
    params.print_timestamps = false;
    params.print_special = false;
    params.no_context = false;
    params.single_segment = false;
    params.token_timestamps = false;
    params.suppress_blank = true;
    params.suppress_nst = true;

    // Anti-hallucination & high-precision Vietnamese/English settings
    params.temperature = 0.0f;
    params.temperature_inc = 0.2f;
    params.entropy_thold = 2.4f;
    params.logprob_thold = -1.0f;
    params.no_speech_thold = 0.6f;

    if (!prompt.empty()) {
        params.initial_prompt = prompt.c_str();
    }

    if (highAccuracy) {
        params.beam_search.beam_size = 5;
        params.beam_search.patience = 1.0f;
    } else {
        params.greedy.best_of = 3;
    }

    if (lang.empty() || lang == "auto") {
        params.language = "auto";
        params.detect_language = false;
    } else {
        params.language = lang.c_str();
    }

    ProgressCtx pctx{env, progressCallback, nullptr};
    if (progressCallback) {
        jclass cbCls = env->GetObjectClass(progressCallback);
        pctx.onProgressMethod = env->GetMethodID(cbCls, "onProgress", "(I)V");
        params.progress_callback = on_whisper_progress;
        params.progress_callback_user_data = &pctx;
    }
    params.abort_callback = on_whisper_abort;
    params.abort_callback_user_data = nullptr;

    LOGI("Running whisper_full on %d samples (lang=%s, threads=%d, beam=%d)",
         (int) nSamples, lang.c_str(), params.n_threads, highAccuracy ? 1 : 0);

    int rc = whisper_full(ctx, params, samples, nSamples);
    env->ReleaseFloatArrayElements(audioSamples, samples, JNI_ABORT);

    if (rc != 0) {
        LOGE("whisper_full returned %d", rc);
        return env->NewStringUTF("[]");
    }

    int nSegments = whisper_full_n_segments(ctx);
    std::string json = "[";
    bool first = true;
    for (int i = 0; i < nSegments; ++i) {
        const char *txt = whisper_full_get_segment_text(ctx, i);
        if (!txt) continue;
        std::string s = txt;
        // Trim whitespace
        size_t start = s.find_first_not_of(" \t\r\n");
        if (start == std::string::npos) continue;
        size_t end = s.find_last_not_of(" \t\r\n");
        std::string trimmed = s.substr(start, end - start + 1);
        if (trimmed.empty()) continue;

        int64_t t0_ms = whisper_full_get_segment_t0(ctx, i) * 10;
        int64_t t1_ms = whisper_full_get_segment_t1(ctx, i) * 10;

        if (!first) json += ",";
        first = false;
        json += "{\"t0\":";
        json += std::to_string(t0_ms);
        json += ",\"t1\":";
        json += std::to_string(t1_ms);
        json += ",\"text\":\"";
        json += json_escape(trimmed.c_str());
        json += "\"}";
    }
    json += "]";

    return env->NewStringUTF(json.c_str());
}

} // extern "C"
