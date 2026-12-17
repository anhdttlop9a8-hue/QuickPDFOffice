package com.tuananh.quickpdf.engine

/**
 * JNI bridge to native ARM64 whisper.cpp v1.7.4 (libwhisper_jni.so).
 * Compiled with FP16 NEON acceleration & 16 KB ELF page alignment.
 */
object WhisperNative {

    interface ProgressCallback {
        fun onProgress(percent: Int)
    }

    @Volatile
    var isLoaded: Boolean = false
        private set

    @Volatile
    var loadError: String? = null
        private set

    init {
        try {
            System.loadLibrary("whisper_jni")
            isLoaded = true
        } catch (t: Throwable) {
            isLoaded = false
            loadError = t.message ?: t.javaClass.simpleName
        }
    }

    @JvmStatic
    external fun initContext(modelPath: String): Long

    @JvmStatic
    external fun freeContext(ctxPtr: Long)

    @JvmStatic
    external fun requestAbort()

    @JvmStatic
    external fun transcribe(
        ctxPtr: Long,
        audioSamples: FloatArray,
        langStr: String,
        initialPromptStr: String?,
        numThreads: Int,
        highAccuracy: Boolean,
        progressCallback: ProgressCallback?
    ): String
}
