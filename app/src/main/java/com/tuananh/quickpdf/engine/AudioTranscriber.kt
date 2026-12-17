package com.tuananh.quickpdf.engine

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlin.math.min

enum class WhisperModelSpec(
    val id: String,
    val fileName: String,
    val title: String,
    val subtitle: String,
    val sizeMb: Int,
    val url: String
) {
    SMALL_Q5_1(
        id = "small_q5_1",
        fileName = "ggml-small-q5_1.bin",
        title = "Whisper Small Q5_1 (~181 MB)",
        subtitle = "Khuyên dùng • Chính xác cao Tiếng Việt & Anh",
        sizeMb = 181,
        url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q5_1.bin"
    ),
    BASE(
        id = "base",
        fileName = "ggml-base.bin",
        title = "Whisper Base (~142 MB)",
        subtitle = "Tốc độ nhanh • Tiết kiệm RAM",
        sizeMb = 142,
        url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin"
    ),
    MEDIUM_Q5_0(
        id = "medium_q5_0",
        fileName = "ggml-medium-q5_0.bin",
        title = "Whisper Medium Q5_0 (~514 MB)",
        subtitle = "Độ chính xác tối đa Offline • Cần máy RAM >= 6GB",
        sizeMb = 514,
        url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-medium-q5_0.bin"
    )
}

enum class CloudWhisperProvider(
    val id: String,
    val label: String,
    val endpoint: String,
    val modelName: String
) {
    GROQ(
        id = "groq",
        label = "Groq Whisper Large-v3-Turbo (Siêu nhanh & chính xác)",
        endpoint = "https://api.groq.com/openai/v1/audio/transcriptions",
        modelName = "whisper-large-v3-turbo"
    ),
    OPENAI(
        id = "openai",
        label = "OpenAI Whisper-1 (Chuẩn quốc tế)",
        endpoint = "https://api.openai.com/v1/audio/transcriptions",
        modelName = "whisper-1"
    )
}

data class TranscriptionResult(
    val segments: List<TranscriptSegment>,
    val durationMs: Long,
    val engineLabel: String,
    val elapsedMs: Long
)

/**
 * Dual-mode High-Accuracy Audio & MP4 Transcription Engine:
 *  1) Primary Offline On-Device: Native ARM64 whisper.cpp (Beam Search + silence-aware chunking)
 *  2) Secondary Cloud Turbo: Groq Whisper Large-v3-Turbo or OpenAI Whisper-1 (user API key)
 */
object AudioTranscriber {

    private const val PREFS_NAME = "quickpdf_whisper_prefs"
    private const val KEY_CLOUD_API = "cloud_api_key"
    private const val KEY_CLOUD_PROVIDER = "cloud_provider"

    // 10-minute chunk window (16 kHz * 600s = 9.6M floats, ~19 MB WAV for cloud)
    private const val CHUNK_SAMPLES = AudioDecoder.TARGET_SAMPLE_RATE * 600
    private const val BOUNDARY_SEARCH_SAMPLES = AudioDecoder.TARGET_SAMPLE_RATE * 10

    fun modelDir(context: Context): File = File(context.filesDir, "whisper_models").apply { mkdirs() }

    fun modelFile(context: Context, spec: WhisperModelSpec): File = File(modelDir(context), spec.fileName)

    fun isModelReady(context: Context, spec: WhisperModelSpec): Boolean {
        val f = modelFile(context, spec)
        return f.exists() && f.length() > 20L * 1024L * 1024L
    }

    fun deleteModel(context: Context, spec: WhisperModelSpec): Boolean {
        val f = modelFile(context, spec)
        return !f.exists() || f.delete()
    }

    fun saveCloudSettings(context: Context, provider: CloudWhisperProvider, apiKey: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_CLOUD_PROVIDER, provider.id)
            .putString(KEY_CLOUD_API, apiKey.trim())
            .apply()
    }

    fun getCloudApiKey(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_CLOUD_API, "").orEmpty()

    fun getCloudProvider(context: Context): CloudWhisperProvider {
        val id = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CLOUD_PROVIDER, CloudWhisperProvider.GROQ.id)
        return CloudWhisperProvider.entries.firstOrNull { it.id == id } ?: CloudWhisperProvider.GROQ
    }

    /**
     * Streams a Whisper GGML model directly from Hugging Face with manual redirect support
     * (handles cross-host 301/302/307 CDN redirects) and atomic rename.
     */
    fun downloadModel(
        context: Context,
        spec: WhisperModelSpec,
        isCancelled: () -> Boolean,
        onProgress: (downloadedBytes: Long, totalBytes: Long, percent: Int) -> Unit
    ): File {
        val dest = modelFile(context, spec)
        val tmp = File(modelDir(context), "${spec.fileName}.download")
        if (tmp.exists()) tmp.delete()

        var currentUrl = spec.url
        var conn: HttpURLConnection? = null
        var redirects = 0

        try {
            while (redirects < 8) {
                val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 20_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "QuickPDFOffice/3.1 (Android)")
                }
                val code = c.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val loc = c.getHeaderField("Location")
                        ?: throw IllegalStateException("Chuyển hướng không hợp lệ ($code)")
                    c.disconnect()
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    redirects++
                } else if (code in 200..299) {
                    conn = c
                    break
                } else {
                    c.disconnect()
                    throw IllegalStateException("Máy chủ trả về lỗi HTTP $code khi tải mô hình")
                }
            }

            val activeConn = conn ?: throw IllegalStateException("Quá nhiều lần chuyển hướng khi tải mô hình")
            val totalBytes = activeConn.contentLengthLong.let {
                if (it > 0L) it else spec.sizeMb * 1024L * 1024L
            }

            BufferedInputStream(activeConn.inputStream, 65536).use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(65536)
                    var downloaded = 0L
                    var lastReport = 0L
                    while (true) {
                        if (isCancelled()) {
                            throw InterruptedException("Đã hủy tải mô hình AI")
                        }
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastReport >= 150L || downloaded >= totalBytes) {
                            lastReport = now
                            val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 99)
                            onProgress(downloaded, totalBytes, pct)
                        }
                    }
                    output.flush()
                }
            }

            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                throw IllegalStateException("Không thể lưu tệp mô hình vào bộ nhớ ứng dụng")
            }
            onProgress(dest.length(), dest.length(), 100)
            return dest
        } catch (t: Throwable) {
            if (tmp.exists()) tmp.delete()
            throw t
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Offline On-Device Transcription via ARM64 whisper.cpp.
     */
    fun transcribeOffline(
        context: Context,
        mediaUri: Uri,
        modelSpec: WhisperModelSpec,
        languageCode: String,
        initialPrompt: String?,
        highAccuracy: Boolean,
        isCancelled: () -> Boolean,
        onStage: (stageLabel: String, overallPercent: Int) -> Unit
    ): TranscriptionResult {
        val startMs = System.currentTimeMillis()
        if (!WhisperNative.isLoaded) {
            throw IllegalStateException("Chưa nạp được lõi Whisper Native: ${WhisperNative.loadError}")
        }
        val model = modelFile(context, modelSpec)
        if (!isModelReady(context, modelSpec)) {
            throw IllegalStateException("Chưa tải mô hình ${modelSpec.title}. Hãy bấm 'Tải mô hình' trước.")
        }

        onStage("Đang tách & giải mã âm thanh 16 kHz...", 2)
        val decoded = AudioDecoder.decodeTo16kMono(context, mediaUri, isCancelled) { pct ->
            onStage("Đang giải mã âm thanh ($pct%)...", 2 + (pct * 13) / 100)
        }

        if (isCancelled()) throw InterruptedException("Đã hủy nhận diện")

        onStage("Đang nạp mô hình AI ${modelSpec.title}...", 16)
        val ctxPtr = WhisperNative.initContext(model.absolutePath)
        if (ctxPtr == 0L) {
            throw IllegalStateException("Không thể nạp tệp mô hình Whisper. Hãy thử xóa và tải lại.")
        }

        try {
            val chunks = buildSmartChunks(decoded.samples16k)
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
            val allSegments = mutableListOf<TranscriptSegment>()

            chunks.forEachIndexed { idx, (startSample, endSample) ->
                if (isCancelled()) throw InterruptedException("Đã hủy nhận diện")

                val slice = if (chunks.size == 1) {
                    decoded.samples16k
                } else {
                    decoded.samples16k.copyOfRange(startSample, endSample)
                }

                val offsetMs = (startSample * 1000L) / AudioDecoder.TARGET_SAMPLE_RATE
                val chunkBasePct = 18 + (idx * 80) / chunks.size
                val chunkSpanPct = 80 / chunks.size
                val chunkTag = if (chunks.size > 1) " (Đoạn ${idx + 1}/${chunks.size})" else ""

                onStage("AI đang nhận diện giọng nói$chunkTag...", chunkBasePct)

                val rawJson = WhisperNative.transcribe(
                    ctxPtr = ctxPtr,
                    audioSamples = slice,
                    langStr = languageCode,
                    initialPromptStr = initialPrompt?.takeIf { it.isNotBlank() },
                    numThreads = threads,
                    highAccuracy = highAccuracy,
                    progressCallback = object : WhisperNative.ProgressCallback {
                        override fun onProgress(percent: Int) {
                            val clamped = percent.coerceIn(0, 100)
                            val overall = (chunkBasePct + (clamped * chunkSpanPct) / 100).coerceIn(18, 99)
                            onStage("AI đang nhận diện$chunkTag • $clamped%", overall)
                        }
                    }
                )

                if (isCancelled()) throw InterruptedException("Đã hủy nhận diện")
                allSegments.addAll(parseNativeSegments(rawJson, offsetMs))
            }

            onStage("Hoàn tất chuẩn hóa văn bản", 100)
            return TranscriptionResult(
                segments = deduplicateHallucinations(allSegments),
                durationMs = decoded.durationMs,
                engineLabel = "Offline ${modelSpec.title}" + if (highAccuracy) " (Beam-5)" else " (Nhanh)",
                elapsedMs = System.currentTimeMillis() - startMs
            )
        } finally {
            WhisperNative.freeContext(ctxPtr)
        }
    }

    /**
     * Optional Cloud Turbo Transcription (Groq Whisper Large-v3-Turbo / OpenAI Whisper-1).
     * Automatically slices audio into <= 10-minute 16 kHz mono WAV chunks (< 20 MB each).
     */
    fun transcribeCloud(
        context: Context,
        mediaUri: Uri,
        provider: CloudWhisperProvider,
        apiKey: String,
        languageCode: String,
        initialPrompt: String?,
        isCancelled: () -> Boolean,
        onStage: (stageLabel: String, overallPercent: Int) -> Unit
    ): TranscriptionResult {
        val startMs = System.currentTimeMillis()
        val key = apiKey.trim()
        if (key.isEmpty()) {
            throw IllegalArgumentException("Chưa nhập API Key cho ${provider.label}")
        }

        onStage("Đang tách âm thanh & nén WAV 16 kHz...", 5)
        val decoded = AudioDecoder.decodeTo16kMono(context, mediaUri, isCancelled) { pct ->
            onStage("Đang giải mã âm thanh ($pct%)...", 5 + (pct * 25) / 100)
        }

        val chunks = buildSmartChunks(decoded.samples16k)
        val allSegments = mutableListOf<TranscriptSegment>()
        val tmpDir = File(context.cacheDir, "whisper_wav").apply { mkdirs() }

        chunks.forEachIndexed { idx, (startSample, endSample) ->
            if (isCancelled()) throw InterruptedException("Đã hủy")
            val wavFile = File(tmpDir, "chunk_${idx}_${System.currentTimeMillis()}.wav")
            try {
                val basePct = 30 + (idx * 68) / chunks.size
                val tag = if (chunks.size > 1) " (Đoạn ${idx + 1}/${chunks.size})" else ""
                onStage("Đang gửi âm thanh lên Cloud AI$tag...", basePct)

                AudioDecoder.writeWav16k(decoded.samples16k, startSample, endSample - startSample, wavFile)
                val offsetMs = (startSample * 1000L) / AudioDecoder.TARGET_SAMPLE_RATE
                val responseBody = uploadWavMultipart(provider, key, wavFile, languageCode, initialPrompt)
                allSegments.addAll(parseCloudVerboseJson(responseBody, offsetMs))
            } finally {
                if (wavFile.exists()) wavFile.delete()
            }
        }

        onStage("Hoàn tất nhận diện Cloud", 100)
        return TranscriptionResult(
            segments = deduplicateHallucinations(allSegments),
            durationMs = decoded.durationMs,
            engineLabel = provider.label,
            elapsedMs = System.currentTimeMillis() - startMs
        )
    }

    /**
     * Splits long recordings into <=10 minute chunks at the quietest 200ms frame near the boundary
     * so words are not sliced in half.
     */
    private fun buildSmartChunks(samples: FloatArray): List<Pair<Int, Int>> {
        val total = samples.size
        if (total <= CHUNK_SAMPLES) return listOf(0 to total)

        val chunks = mutableListOf<Pair<Int, Int>>()
        var start = 0
        while (start < total) {
            val nominalEnd = start + CHUNK_SAMPLES
            if (nominalEnd >= total) {
                chunks.add(start to total)
                break
            }
            val searchFrom = (nominalEnd - BOUNDARY_SEARCH_SAMPLES).coerceAtLeast(start + AudioDecoder.TARGET_SAMPLE_RATE * 30)
            val searchTo = min(nominalEnd + BOUNDARY_SEARCH_SAMPLES, total)
            val win = AudioDecoder.TARGET_SAMPLE_RATE / 5 // 200 ms window
            var bestCut = nominalEnd
            var bestEnergy = Double.MAX_VALUE
            var i = searchFrom
            while (i + win < searchTo) {
                var e = 0.0
                for (j in 0 until win step 4) {
                    val v = samples[i + j].toDouble()
                    e += v * v
                }
                if (e < bestEnergy) {
                    bestEnergy = e
                    bestCut = i + win / 2
                }
                i += win / 2
            }
            chunks.add(start to bestCut)
            start = bestCut
        }
        return chunks
    }

    private fun parseNativeSegments(rawJson: String, offsetMs: Long): List<TranscriptSegment> {
        val arr = JSONArray(rawJson)
        val out = mutableListOf<TranscriptSegment>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val txt = obj.optString("text", "").trim()
            if (txt.isEmpty()) continue
            val t0 = obj.optLong("t0", 0L) + offsetMs
            val t1 = obj.optLong("t1", t0) + offsetMs
            out.add(TranscriptSegment(t0, t1, txt))
        }
        return out
    }

    private fun parseCloudVerboseJson(rawJson: String, offsetMs: Long): List<TranscriptSegment> {
        val root = JSONObject(rawJson)
        val out = mutableListOf<TranscriptSegment>()
        val segs = root.optJSONArray("segments")
        if (segs != null && segs.length() > 0) {
            for (i in 0 until segs.length()) {
                val s = segs.getJSONObject(i)
                val txt = s.optString("text", "").trim()
                if (txt.isEmpty()) continue
                val t0 = (s.optDouble("start", 0.0) * 1000.0).toLong() + offsetMs
                val t1 = (s.optDouble("end", 0.0) * 1000.0).toLong() + offsetMs
                out.add(TranscriptSegment(t0, t1, txt))
            }
        } else {
            val fullText = root.optString("text", "").trim()
            if (fullText.isNotEmpty()) {
                out.add(TranscriptSegment(offsetMs, offsetMs + 1000L, fullText))
            }
        }
        return out
    }

    private fun uploadWavMultipart(
        provider: CloudWhisperProvider,
        apiKey: String,
        wavFile: File,
        languageCode: String,
        initialPrompt: String?
    ): String {
        val boundary = "----QuickPDFWhisper${UUID.randomUUID().toString().replace("-", "")}"
        val crlf = "\r\n"
        val conn = (URL(provider.endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            doInput = true
            connectTimeout = 25_000
            readTimeout = 180_000
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }

        try {
            DataOutputStream(conn.outputStream).use { dos ->
                fun writeField(name: String, value: String) {
                    dos.writeBytes("--$boundary$crlf")
                    dos.writeBytes("Content-Disposition: form-data; name=\"$name\"$crlf$crlf")
                    dos.write(value.toByteArray(Charsets.UTF_8))
                    dos.writeBytes(crlf)
                }

                writeField("model", provider.modelName)
                writeField("response_format", "verbose_json")
                writeField("temperature", "0")
                if (languageCode.isNotBlank() && languageCode != "auto") {
                    writeField("language", languageCode)
                }
                if (!initialPrompt.isNullOrBlank()) {
                    writeField("prompt", initialPrompt.trim())
                }

                dos.writeBytes("--$boundary$crlf")
                dos.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"$crlf")
                dos.writeBytes("Content-Type: audio/wav$crlf$crlf")
                FileInputStream(wavFile).use { fis ->
                    val buf = ByteArray(32768)
                    while (true) {
                        val n = fis.read(buf)
                        if (n <= 0) break
                        dos.write(buf, 0, n)
                    }
                }
                dos.writeBytes(crlf)
                dos.writeBytes("--$boundary--$crlf")
                dos.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.let { s ->
                BufferedReader(InputStreamReader(s, Charsets.UTF_8)).use { it.readText() }
            }.orEmpty()

            if (code !in 200..299) {
                throw IllegalStateException("Lỗi Cloud API ($code): ${text.take(240)}")
            }
            return text
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Filters out repetitive hallucinated loops that Whisper occasionally emits on long music/silence.
     */
    private fun deduplicateHallucinations(raw: List<TranscriptSegment>): List<TranscriptSegment> {
        val out = mutableListOf<TranscriptSegment>()
        var lastNorm = ""
        var repeatCount = 0
        for (seg in raw) {
            val norm = seg.text.trim().lowercase()
            if (norm.isEmpty()) continue
            if (norm == lastNorm) {
                repeatCount++
                if (repeatCount >= 2) continue
            } else {
                lastNorm = norm
                repeatCount = 0
            }
            out.add(seg)
        }
        return out
    }
}
