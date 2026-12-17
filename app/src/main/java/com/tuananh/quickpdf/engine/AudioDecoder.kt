package com.tuananh.quickpdf.engine

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class DecodedAudio(
    val samples16k: FloatArray,
    val durationMs: Long,
    val originalSampleRate: Int,
    val originalChannels: Int
)

/**
 * Native Android MediaExtractor + MediaCodec decoder.
 * Extracts the audio track from any audio recording (MP3, M4A, WAV, AAC, OGG, FLAC, AMR, 3GP)
 * or video container (MP4, MKV, MOV, WebM), mixes to mono, linearly resamples to 16 kHz float PCM,
 * removes DC offset, and gently normalizes quiet recordings for maximum Whisper accuracy.
 */
object AudioDecoder {

    const val TARGET_SAMPLE_RATE = 16_000
    private const val TIMEOUT_US = 15_000L

    fun decodeTo16kMono(
        context: Context,
        uri: Uri,
        isCancelled: () -> Boolean = { false },
        onProgress: (percent: Int) -> Unit = {}
    ): DecodedAudio {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null

        try {
            val afd = context.contentResolver.openAssetFileDescriptor(uri, "r")
                ?: throw IllegalStateException("Không thể mở tệp âm thanh/video đã chọn")
            afd.use {
                extractor.setDataSource(it.fileDescriptor, it.startOffset, it.length)
            }

            var audioTrackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    inputFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || inputFormat == null) {
                throw IllegalArgumentException("Tệp này không chứa rãnh âm thanh (audio track)")
            }

            extractor.selectTrack(audioTrackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalArgumentException("Không xác định được định dạng âm thanh")

            val durationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION)
            } else {
                0L
            }

            var srcSampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                44_100
            }
            var srcChannels = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                1
            }
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            if (inputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                pcmEncoding = inputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
            }

            // Pre-size output buffer based on duration when known
            val estimatedSamples = if (durationUs > 0L) {
                ((durationUs / 1_000_000.0) * TARGET_SAMPLE_RATE).toInt().coerceIn(TARGET_SAMPLE_RATE, 16_000 * 60 * 90)
            } else {
                TARGET_SAMPLE_RATE * 60
            }
            var outBuf = FloatArray(estimatedSamples)
            var outLen = 0

            fun appendSample(v: Float) {
                if (outLen >= outBuf.size) {
                    val newCap = max(outBuf.size * 2, outLen + TARGET_SAMPLE_RATE * 10)
                    outBuf = outBuf.copyOf(newCap)
                }
                outBuf[outLen++] = v
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var lastReportedPct = -1

            // Streaming linear resampler state across codec output chunks
            var step = srcSampleRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
            var pos = 0.0
            var prevMono = 0f
            var hasPrev = false

            while (!outputDone) {
                if (isCancelled()) {
                    throw InterruptedException("Đã hủy giải mã âm thanh")
                }

                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val pts = extractor.sampleTime
                                codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFmt = codec.outputFormat
                        if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            srcSampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            step = srcSampleRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            srcChannels = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = newFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                    outIdx >= 0 -> {
                        val buf = codec.getOutputBuffer(outIdx)
                        if (buf != null && info.size > 0) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            val chunk = buf.slice().order(ByteOrder.LITTLE_ENDIAN)

                            val monoChunk = decodeMonoChunk(chunk, srcChannels, pcmEncoding)
                            if (monoChunk.isNotEmpty()) {
                                if (srcSampleRate == TARGET_SAMPLE_RATE) {
                                    for (s in monoChunk) appendSample(s)
                                } else {
                                    // Continuous linear interpolation using previous chunk's tail sample
                                    val n = monoChunk.size
                                    var iPos = pos
                                    while (iPos < n) {
                                        val idx0 = iPos.toInt()
                                        val frac = (iPos - idx0).toFloat()
                                        val s0: Float
                                        val s1: Float
                                        if (idx0 == 0 && hasPrev && iPos < 0.0) {
                                            s0 = prevMono
                                            s1 = monoChunk[0]
                                        } else {
                                            s0 = monoChunk[idx0.coerceIn(0, n - 1)]
                                            s1 = if (idx0 + 1 < n) monoChunk[idx0 + 1] else s0
                                        }
                                        appendSample(s0 + (s1 - s0) * frac)
                                        iPos += step
                                    }
                                    pos = iPos - n
                                    prevMono = monoChunk[n - 1]
                                    hasPrev = true
                                }
                            }

                            if (durationUs > 0L && info.presentationTimeUs > 0L) {
                                val pct = ((info.presentationTimeUs * 100L) / durationUs).toInt().coerceIn(0, 99)
                                if (pct != lastReportedPct) {
                                    lastReportedPct = pct
                                    onProgress(pct)
                                }
                            }
                        }

                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }

            if (outLen == 0) {
                throw IllegalStateException("Không giải mã được dữ liệu âm thanh từ tệp này")
            }

            val samples = outBuf.copyOf(outLen)
            preprocessSpeech(samples)
            onProgress(100)

            val actualDurationMs = (samples.size * 1000L) / TARGET_SAMPLE_RATE
            return DecodedAudio(
                samples16k = samples,
                durationMs = max(actualDurationMs, durationUs / 1000L),
                originalSampleRate = srcSampleRate,
                originalChannels = srcChannels
            )
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
        }
    }

    private fun decodeMonoChunk(buf: java.nio.ByteBuffer, channels: Int, pcmEncoding: Int): FloatArray {
        val ch = channels.coerceAtLeast(1)
        return when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val floats = buf.asFloatBuffer()
                val frames = floats.remaining() / ch
                val mono = FloatArray(frames)
                for (f in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until ch) sum += floats.get()
                    mono[f] = (sum / ch).coerceIn(-1f, 1f)
                }
                mono
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                val frames = buf.remaining() / ch
                val mono = FloatArray(frames)
                for (f in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until ch) {
                        val unsigned = buf.get().toInt() and 0xFF
                        sum += (unsigned - 128) / 128f
                    }
                    mono[f] = (sum / ch).coerceIn(-1f, 1f)
                }
                mono
            }
            else -> { // ENCODING_PCM_16BIT
                val shorts = buf.asShortBuffer()
                val frames = shorts.remaining() / ch
                val mono = FloatArray(frames)
                for (f in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until ch) sum += shorts.get() / 32768f
                    mono[f] = (sum / ch).coerceIn(-1f, 1f)
                }
                mono
            }
        }
    }

    /**
     * Removes DC offset and boosts quiet recordings without clipping so Whisper's mel spectrogram
     * receives clear speech energy.
     */
    private fun preprocessSpeech(samples: FloatArray) {
        if (samples.isEmpty()) return
        var sum = 0.0
        for (s in samples) sum += s
        val mean = (sum / samples.size).toFloat()

        var peak = 0f
        for (i in samples.indices) {
            val v = samples[i] - mean
            samples[i] = v
            val a = abs(v)
            if (a > peak) peak = a
        }

        if (peak in 0.004f..0.85f) {
            val gain = min(0.92f / peak, 12.0f)
            for (i in samples.indices) {
                samples[i] = (samples[i] * gain).coerceIn(-1f, 1f)
            }
        }
    }

    /**
     * Writes a slice of 16 kHz mono float samples to a standard 16-bit PCM WAV file.
     */
    fun writeWav16k(samples: FloatArray, startIndex: Int, length: Int, outFile: File) {
        val count = length.coerceAtMost(samples.size - startIndex).coerceAtLeast(0)
        val dataBytes = count * 2
        val totalChunkSize = 36 + dataBytes

        BufferedOutputStream(FileOutputStream(outFile), 65536).use { out ->
            fun writeAscii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
            fun writeIntLE(v: Int) {
                out.write(v and 0xFF)
                out.write((v ushr 8) and 0xFF)
                out.write((v ushr 16) and 0xFF)
                out.write((v ushr 24) and 0xFF)
            }
            fun writeShortLE(v: Int) {
                out.write(v and 0xFF)
                out.write((v ushr 8) and 0xFF)
            }

            writeAscii("RIFF")
            writeIntLE(totalChunkSize)
            writeAscii("WAVE")
            writeAscii("fmt ")
            writeIntLE(16)                      // PCM fmt chunk size
            writeShortLE(1)                     // PCM format
            writeShortLE(1)                     // Mono
            writeIntLE(TARGET_SAMPLE_RATE)      // 16000 Hz
            writeIntLE(TARGET_SAMPLE_RATE * 2)  // ByteRate
            writeShortLE(2)                     // BlockAlign
            writeShortLE(16)                    // BitsPerSample
            writeAscii("data")
            writeIntLE(dataBytes)

            for (i in 0 until count) {
                val f = samples[startIndex + i].coerceIn(-1f, 1f)
                val s = (f * 32767f).toInt().coerceIn(-32768, 32767)
                writeShortLE(s)
            }
        }
    }
}
