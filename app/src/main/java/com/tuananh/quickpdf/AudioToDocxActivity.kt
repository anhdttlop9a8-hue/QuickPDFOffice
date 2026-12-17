package com.tuananh.quickpdf

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tuananh.quickpdf.databinding.ActivityAudioToDocxBinding
import com.tuananh.quickpdf.engine.AudioTranscriber
import com.tuananh.quickpdf.engine.CloudWhisperProvider
import com.tuananh.quickpdf.engine.DocxWriter
import com.tuananh.quickpdf.engine.DocumentRepository
import com.tuananh.quickpdf.engine.TranscriptSegment
import com.tuananh.quickpdf.engine.WhisperModelSpec
import com.tuananh.quickpdf.engine.WhisperNative
import com.tuananh.quickpdf.ui.SpringTouch
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dedicated High-Accuracy Audio Recording & MP4 -> Text / Microsoft Word (.DOCX) / .SRT Activity.
 * Powered by native ARM64 whisper.cpp v1.7.4 (offline) + optional Cloud Whisper Turbo.
 */
class AudioToDocxActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_MEDIA_URI = "extra_media_uri"
        const val DOCX_MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    }

    private lateinit var binding: ActivityAudioToDocxBinding
    private val worker = Executors.newSingleThreadExecutor()

    private var selectedMediaUri: Uri? = null
    private var selectedFileName: String = ""
    private var selectedFileSizeLabel: String = ""

    private var useCloudEngine = false
    private var selectedModel = WhisperModelSpec.SMALL_Q5_1
    private var selectedCloudProvider = CloudWhisperProvider.GROQ
    private var selectedLangCode = "vi"
    private var selectedLangLabel = "Tiếng Việt"
    private var includeTimestamps = false

    private var lastSegments: List<TranscriptSegment> = emptyList()
    private var lastDurationMs: Long = 0L
    private var lastEngineLabel: String = ""

    private val isBusy = AtomicBoolean(false)
    private val cancelFlag = AtomicBoolean(false)

    private var pendingExportFile: File? = null
    private var pendingExportMime: String = DOCX_MIME

    private val pickMediaLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
            }
            applySelectedMedia(uri)
        }
    }

    private val saveFileLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { destUri ->
        val src = pendingExportFile
        if (destUri == null || src == null || !src.exists()) return@registerForActivityResult
        worker.execute {
            try {
                contentResolver.openOutputStream(destUri)?.use { out ->
                    src.inputStream().use { it.copyTo(out) }
                }
                if (pendingExportMime == DOCX_MIME) {
                    DocumentRepository.recordOpened(this, destUri)
                }
                runOnUiThread {
                    Toast.makeText(this, "Đã lưu tệp thành công!", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Lỗi lưu tệp: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityAudioToDocxBinding.inflate(layoutInflater)
        setContentView(binding.root)

        selectedCloudProvider = AudioTranscriber.getCloudProvider(this)
        binding.etCloudApiKey.setText(AudioTranscriber.getCloudApiKey(this))

        setupInteractions()
        refreshEngineUi()
        refreshModelUi()
        refreshCloudUi()
        refreshLanguageUi()
        refreshTimestampToggleUi()

        handleIncomingIntent(intent)
    }

    override fun onDestroy() {
        cancelFlag.set(true)
        if (WhisperNative.isLoaded) WhisperNative.requestAbort()
        worker.shutdownNow()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val extraUri = intent.getStringExtra(EXTRA_MEDIA_URI)
        if (!extraUri.isNullOrBlank()) {
            applySelectedMedia(Uri.parse(extraUri))
            return
        }
        if (intent.action == Intent.ACTION_SEND) {
            val uri = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            if (uri != null) applySelectedMedia(uri)
        } else if (intent.action == Intent.ACTION_VIEW && intent.data != null) {
            applySelectedMedia(intent.data!!)
        }
    }

    private fun setupInteractions() {
        listOf(
            binding.btnBack, binding.btnPickMedia, binding.btnModelAction,
            binding.btnStartTranscribe, binding.btnCancelTask,
            binding.btnExportDocx, binding.btnPreviewDocx,
            binding.btnExportTxt, binding.btnExportSrt, binding.btnCopyText
        ).forEach { SpringTouch.attach(it) }

        binding.btnBack.setOnClickListener { finish() }

        binding.btnPickMedia.setOnClickListener {
            pickMediaLauncher.launch(
                arrayOf(
                    "audio/*",
                    "video/mp4",
                    "video/x-matroska",
                    "video/quicktime",
                    "video/webm",
                    "video/*"
                )
            )
        }

        // Engine switch
        binding.chipEngineOffline.setOnClickListener {
            useCloudEngine = false
            refreshEngineUi()
        }
        binding.chipEngineCloud.setOnClickListener {
            useCloudEngine = true
            refreshEngineUi()
        }

        // Cloud provider switch
        binding.chipCloudGroq.setOnClickListener {
            selectedCloudProvider = CloudWhisperProvider.GROQ
            refreshCloudUi()
        }
        binding.chipCloudOpenAi.setOnClickListener {
            selectedCloudProvider = CloudWhisperProvider.OPENAI
            refreshCloudUi()
        }

        // Model selector
        binding.btnSelectModel.setOnClickListener {
            if (isBusy.get()) return@setOnClickListener
            val specs = WhisperModelSpec.entries
            val labels = specs.map { spec ->
                val badge = if (AudioTranscriber.isModelReady(this, spec)) " [Đã tải]" else ""
                "${spec.title}$badge\n${spec.subtitle}"
            }.toTypedArray()

            MaterialAlertDialogBuilder(this, R.style.Theme_QuickPDFOffice_Dialog)
                .setTitle("Chọn mô hình Whisper Offline")
                .setItems(labels) { _, which ->
                    selectedModel = specs[which]
                    refreshModelUi()
                }
                .show()
        }

        // Download or delete model
        binding.btnModelAction.setOnClickListener {
            if (isBusy.get()) {
                toast("Đang bận xử lý tác vụ khác")
                return@setOnClickListener
            }
            if (AudioTranscriber.isModelReady(this, selectedModel)) {
                MaterialAlertDialogBuilder(this, R.style.Theme_QuickPDFOffice_Dialog)
                    .setTitle("Xóa mô hình ${selectedModel.title}?")
                    .setMessage("Thao tác này giải phóng ~${selectedModel.sizeMb} MB bộ nhớ máy. Bạn có thể tải lại bất cứ lúc nào.")
                    .setPositiveButton("Xóa") { _, _ ->
                        AudioTranscriber.deleteModel(this, selectedModel)
                        refreshModelUi()
                        toast("Đã xóa mô hình")
                    }
                    .setNegativeButton("Giữ lại", null)
                    .show()
            } else {
                startModelDownload(selectedModel)
            }
        }

        // Languages
        binding.chipLangVi.setOnClickListener { selectLanguage("vi", "Tiếng Việt") }
        binding.chipLangAuto.setOnClickListener { selectLanguage("auto", "Tự động") }
        binding.chipLangEn.setOnClickListener { selectLanguage("en", "Tiếng Anh") }
        binding.chipLangZh.setOnClickListener { selectLanguage("zh", "Tiếng Trung") }

        // Start / Cancel transcription
        binding.btnStartTranscribe.setOnClickListener { startTranscription() }
        binding.btnCancelTask.setOnClickListener {
            cancelFlag.set(true)
            if (WhisperNative.isLoaded) WhisperNative.requestAbort()
            binding.tvTranscribeStatus.text = "Đang dừng tác vụ..."
        }

        // Toggle timestamps display
        binding.btnToggleTimestamps.setOnClickListener {
            includeTimestamps = !includeTimestamps
            refreshTimestampToggleUi()
            if (lastSegments.isNotEmpty()) {
                binding.etTranscriptResult.setText(DocxWriter.formatPlainText(lastSegments, includeTimestamps))
            }
        }

        // Export actions
        binding.btnExportDocx.setOnClickListener { exportDocx(saveViaSaf = true) }
        binding.btnPreviewDocx.setOnClickListener { showPreviewOrShareSheet() }
        binding.btnExportTxt.setOnClickListener { exportPlainText() }
        binding.btnExportSrt.setOnClickListener { exportSrtSubtitles() }
        binding.btnCopyText.setOnClickListener {
            val txt = binding.etTranscriptResult.text?.toString().orEmpty().trim()
            if (txt.isEmpty()) {
                toast("Chưa có văn bản để sao chép")
                return@setOnClickListener
            }
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("QuickPDF Transcript", txt))
            toast("Đã sao chép toàn bộ văn bản")
        }
    }

    private fun applySelectedMedia(uri: Uri) {
        selectedMediaUri = uri
        val (name, sizeBytes) = queryFileInfo(uri)
        selectedFileName = name
        selectedFileSizeLabel = formatSize(sizeBytes)
        val ext = name.substringAfterLast('.', "").uppercase()
        val kind = if (ext in listOf("MP4", "MKV", "MOV", "WEBM", "AVI", "3GP")) "Video $ext" else "Âm thanh ${ext.ifEmpty { "AUDIO" }}"

        binding.tvSelectedFileName.text = name
        binding.tvSelectedFileMeta.text = "$kind • $selectedFileSizeLabel • Sẵn sàng chuyển đổi"
    }

    private fun selectLanguage(code: String, label: String) {
        selectedLangCode = code
        selectedLangLabel = label
        refreshLanguageUi()
    }

    private fun refreshEngineUi() {
        stylePill(binding.chipEngineOffline, !useCloudEngine)
        stylePill(binding.chipEngineCloud, useCloudEngine)
        binding.sectionOfflineModel.visibility = if (!useCloudEngine) View.VISIBLE else View.GONE
        binding.sectionCloudApi.visibility = if (useCloudEngine) View.VISIBLE else View.GONE
    }

    private fun refreshCloudUi() {
        stylePill(binding.chipCloudGroq, selectedCloudProvider == CloudWhisperProvider.GROQ)
        stylePill(binding.chipCloudOpenAi, selectedCloudProvider == CloudWhisperProvider.OPENAI)
    }

    private fun refreshLanguageUi() {
        stylePill(binding.chipLangVi, selectedLangCode == "vi")
        stylePill(binding.chipLangAuto, selectedLangCode == "auto")
        stylePill(binding.chipLangEn, selectedLangCode == "en")
        stylePill(binding.chipLangZh, selectedLangCode == "zh")
    }

    private fun refreshTimestampToggleUi() {
        binding.btnToggleTimestamps.text = if (includeTimestamps) "Mốc giờ: Bật" else "Mốc giờ: Tắt"
        stylePill(binding.btnToggleTimestamps, includeTimestamps)
    }

    private fun refreshModelUi() {
        binding.tvModelTitle.text = selectedModel.title
        binding.tvModelSubtitle.text = selectedModel.subtitle
        val ready = AudioTranscriber.isModelReady(this, selectedModel)
        if (ready) {
            val fileMb = AudioTranscriber.modelFile(this, selectedModel).length() / (1024f * 1024f)
            binding.tvModelStatus.text = String.format(Locale.US, "Trạng thái: Sẵn sàng Offline (%.0f MB)", fileMb)
            binding.tvModelStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_emerald))
            binding.btnModelAction.text = "Xóa bớt"
            binding.btnModelAction.setTextColor(ContextCompat.getColor(this, R.color.accent_rose))
        } else {
            binding.tvModelStatus.text = "Trạng thái: Chưa tải (~${selectedModel.sizeMb} MB, tải 1 lần)"
            binding.tvModelStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_amber))
            binding.btnModelAction.text = "Tải mô hình"
            binding.btnModelAction.setTextColor(ContextCompat.getColor(this, R.color.ios_blue))
        }
    }

    private fun stylePill(tv: android.widget.TextView, active: Boolean) {
        if (active) {
            tv.setBackgroundResource(R.drawable.glass_pill_active)
            tv.setTextColor(Color.WHITE)
            tv.paint.isFakeBoldText = true
        } else {
            tv.setBackgroundResource(R.drawable.glass_pill)
            tv.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            tv.paint.isFakeBoldText = false
        }
        tv.invalidate()
    }

    private fun setBusyUi(busy: Boolean) {
        isBusy.set(busy)
        binding.btnStartTranscribe.isEnabled = !busy
        binding.btnStartTranscribe.alpha = if (busy) 0.55f else 1f
        binding.btnPickMedia.isEnabled = !busy
        binding.btnCancelTask.visibility = if (busy) View.VISIBLE else View.GONE
    }

    private fun startModelDownload(spec: WhisperModelSpec) {
        if (!isBusy.compareAndSet(false, true)) return
        cancelFlag.set(false)
        setBusyUi(true)
        binding.downloadProgressContainer.visibility = View.VISIBLE
        binding.pbModelDownload.progress = 0
        binding.tvDownloadProgress.text = "Đang kết nối Hugging Face..."

        worker.execute {
            try {
                AudioTranscriber.downloadModel(
                    context = this,
                    spec = spec,
                    isCancelled = { cancelFlag.get() }
                ) { downloaded, total, pct ->
                    val dlMb = downloaded / (1024f * 1024f)
                    val totMb = total / (1024f * 1024f)
                    runOnUiThread {
                        binding.pbModelDownload.progress = pct
                        binding.tvDownloadProgress.text = String.format(
                            Locale.US, "Đang tải %s: %.1f / %.1f MB (%d%%)", spec.fileName, dlMb, totMb, pct
                        )
                    }
                }
                runOnUiThread {
                    binding.downloadProgressContainer.visibility = View.GONE
                    setBusyUi(false)
                    refreshModelUi()
                    toast("Đã tải xong ${spec.title}! Dùng Offline vĩnh viễn.")
                }
            } catch (e: InterruptedException) {
                runOnUiThread {
                    binding.downloadProgressContainer.visibility = View.GONE
                    setBusyUi(false)
                    refreshModelUi()
                    toast("Đã hủy tải mô hình")
                }
            } catch (e: Exception) {
                runOnUiThread {
                    binding.downloadProgressContainer.visibility = View.GONE
                    setBusyUi(false)
                    refreshModelUi()
                    toast("Lỗi tải mô hình: ${e.message}")
                }
            }
        }
    }

    private fun startTranscription() {
        val uri = selectedMediaUri
        if (uri == null) {
            toast("Hãy chọn tệp ghi âm hoặc video MP4 trước")
            return
        }
        if (isBusy.get()) return

        val prompt = binding.etContextPrompt.text?.toString()?.trim()
        val highAcc = binding.swHighAccuracy.isChecked

        if (!useCloudEngine) {
            if (!WhisperNative.isLoaded) {
                toast("Lỗi thư viện Native Whisper: ${WhisperNative.loadError}")
                return
            }
            if (!AudioTranscriber.isModelReady(this, selectedModel)) {
                MaterialAlertDialogBuilder(this, R.style.Theme_QuickPDFOffice_Dialog)
                    .setTitle("Cần tải mô hình AI 1 lần")
                    .setMessage("Mô hình ${selectedModel.title} giúp chuyển giọng nói sang văn bản chính xác cao hoàn toàn Offline trên máy.\n\nBạn muốn tải ngay bây giờ không?")
                    .setPositiveButton("Tải ngay (~${selectedModel.sizeMb} MB)") { _, _ ->
                        startModelDownload(selectedModel)
                    }
                    .setNegativeButton("Để sau", null)
                    .show()
                return
            }
        } else {
            val apiKey = binding.etCloudApiKey.text?.toString()?.trim().orEmpty()
            if (apiKey.isEmpty()) {
                toast("Hãy nhập API Key (${selectedCloudProvider.name}) trước")
                return
            }
            AudioTranscriber.saveCloudSettings(this, selectedCloudProvider, apiKey)
        }

        cancelFlag.set(false)
        setBusyUi(true)
        binding.transcribeProgressBox.visibility = View.VISIBLE
        binding.pbTranscribe.progress = 2
        binding.tvTranscribeStatus.text = "Đang khởi chạy công cụ nhận diện..."

        val apiKeySnapshot = binding.etCloudApiKey.text?.toString()?.trim().orEmpty()

        worker.execute {
            try {
                val result = if (!useCloudEngine) {
                    AudioTranscriber.transcribeOffline(
                        context = this,
                        mediaUri = uri,
                        modelSpec = selectedModel,
                        languageCode = selectedLangCode,
                        initialPrompt = prompt,
                        highAccuracy = highAcc,
                        isCancelled = { cancelFlag.get() }
                    ) { stage, pct ->
                        runOnUiThread {
                            binding.pbTranscribe.progress = pct
                            binding.tvTranscribeStatus.text = stage
                        }
                    }
                } else {
                    AudioTranscriber.transcribeCloud(
                        context = this,
                        mediaUri = uri,
                        provider = selectedCloudProvider,
                        apiKey = apiKeySnapshot,
                        languageCode = selectedLangCode,
                        initialPrompt = prompt,
                        isCancelled = { cancelFlag.get() }
                    ) { stage, pct ->
                        runOnUiThread {
                            binding.pbTranscribe.progress = pct
                            binding.tvTranscribeStatus.text = stage
                        }
                    }
                }

                val formatted = DocxWriter.formatPlainText(result.segments, includeTimestamps)
                runOnUiThread {
                    setBusyUi(false)
                    binding.pbTranscribe.progress = 100
                    lastSegments = result.segments
                    lastDurationMs = result.durationMs
                    lastEngineLabel = result.engineLabel

                    binding.etTranscriptResult.setText(formatted)
                    val words = formatted.trim().split(Regex("\\s+")).count { it.isNotBlank() }
                    val sec = result.elapsedMs / 1000.0
                    binding.tvTranscribeStatus.text = String.format(
                        Locale.US, "Hoàn tất trong %.1fs • %d đoạn • %d từ", sec, result.segments.size, words
                    )
                    binding.tvResultStats.text = "Thời lượng ${DocxWriter.formatTimestamp(result.durationMs)} • $words từ • ${result.engineLabel}"

                    if (formatted.isBlank()) {
                        toast("Không phát hiện lời nói rõ ràng trong tệp âm thanh")
                    } else {
                        toast("Chuyển đổi hoàn tất! Bấm 'Xuất Word (.DOCX)' để lưu.")
                    }
                }
            } catch (e: InterruptedException) {
                runOnUiThread {
                    setBusyUi(false)
                    binding.tvTranscribeStatus.text = "Đã dừng theo yêu cầu"
                }
            } catch (e: Exception) {
                runOnUiThread {
                    setBusyUi(false)
                    binding.tvTranscribeStatus.text = "Lỗi: ${e.message}"
                    toast("Lỗi chuyển đổi: ${e.message}")
                }
            }
        }
    }

    private fun buildTempDocx(): File? {
        val body = binding.etTranscriptResult.text?.toString().orEmpty().trim()
        if (body.isEmpty()) {
            toast("Chưa có nội dung văn bản để xuất .DOCX")
            return null
        }
        val base = selectedFileName.substringBeforeLast('.').ifBlank { "GhiAm_${timestamp()}" }
        val cleanBase = base.replace(Regex("[^\\p{L}\\p{N}_\\- ]"), "_").take(48).trim()
        val outDir = File(cacheDir, "exports").apply { mkdirs() }
        val outFile = File(outDir, "${cleanBase}_QuickPDF.docx")

        FileOutputStream(outFile).use { fos ->
            DocxWriter.writeDocx(
                title = base.ifBlank { "Bản chép lời QuickPDF Office" },
                sourceName = selectedFileName.ifBlank { "Tệp ghi âm" },
                durationLabel = if (lastDurationMs > 0) DocxWriter.formatTimestamp(lastDurationMs) else "Không rõ",
                engineLabel = lastEngineLabel.ifBlank { "Whisper AI" },
                languageLabel = selectedLangLabel,
                editedBodyText = body,
                outStream = fos
            )
        }
        return outFile
    }

    private fun exportDocx(saveViaSaf: Boolean) {
        try {
            val docxFile = buildTempDocx() ?: return
            pendingExportFile = docxFile
            pendingExportMime = DOCX_MIME
            if (saveViaSaf) {
                saveFileLauncher.launch(docxFile.name)
            }
        } catch (e: Exception) {
            toast("Lỗi tạo tệp .DOCX: ${e.message}")
        }
    }

    private fun showPreviewOrShareSheet() {
        val docxFile = try {
            buildTempDocx()
        } catch (e: Exception) {
            toast("Lỗi tạo tệp .DOCX: ${e.message}")
            return
        } ?: return

        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", docxFile)

        MaterialAlertDialogBuilder(this, R.style.Theme_QuickPDFOffice_Dialog)
            .setTitle(docxFile.name)
            .setItems(
                arrayOf(
                    "Mở xem ngay trong QuickPDF Reader",
                    "Chia sẻ tệp Word (.DOCX) qua Zalo / Gmail",
                    "Lưu tệp Word (.DOCX) vào thư mục máy"
                )
            ) { _, which ->
                when (which) {
                    0 -> {
                        val i = Intent(this, DocumentViewerActivity::class.java).apply {
                            putExtra(DocumentViewerActivity.EXTRA_URI, uri.toString())
                            putExtra(DocumentViewerActivity.EXTRA_NAME, docxFile.name)
                            putExtra(DocumentViewerActivity.EXTRA_AUTO_TRANSLATE, false)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(i)
                    }
                    1 -> {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = DOCX_MIME
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(Intent.createChooser(share, "Chia sẻ ${docxFile.name}"))
                    }
                    2 -> {
                        pendingExportFile = docxFile
                        pendingExportMime = DOCX_MIME
                        saveFileLauncher.launch(docxFile.name)
                    }
                }
            }
            .show()
    }

    private fun exportPlainText() {
        val body = binding.etTranscriptResult.text?.toString().orEmpty().trim()
        if (body.isEmpty()) {
            toast("Chưa có văn bản để lưu .TXT")
            return
        }
        val base = selectedFileName.substringBeforeLast('.').ifBlank { "Transcript_${timestamp()}" }
        val outDir = File(cacheDir, "exports").apply { mkdirs() }
        val file = File(outDir, "${base}_QuickPDF.txt")
        file.writeText(body, Charsets.UTF_8)
        pendingExportFile = file
        pendingExportMime = "text/plain"
        saveFileLauncher.launch(file.name)
    }

    private fun exportSrtSubtitles() {
        if (lastSegments.isEmpty()) {
            toast("Cần chạy chuyển đổi AI trước để tạo phụ đề .SRT có mốc giờ")
            return
        }
        val base = selectedFileName.substringBeforeLast('.').ifBlank { "Subtitle_${timestamp()}" }
        val outDir = File(cacheDir, "exports").apply { mkdirs() }
        val file = File(outDir, "${base}_QuickPDF.srt")
        file.writeText(DocxWriter.formatSrt(lastSegments), Charsets.UTF_8)
        pendingExportFile = file
        pendingExportMime = "application/x-subrip"
        saveFileLauncher.launch(file.name)
    }

    private fun queryFileInfo(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "audio_file"
        var size = -1L
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) {
                        val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                        if (nIdx >= 0 && !c.isNull(nIdx)) name = c.getString(nIdx)
                        if (sIdx >= 0 && !c.isNull(sIdx)) size = c.getLong(sIdx)
                    }
                }
        } catch (_: Exception) {
        }
        return name to size
    }

    private fun formatSize(bytes: Long): String {
        if (bytes <= 0L) return "Không rõ dung lượng"
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) String.format(Locale.US, "%.2f MB", mb)
        else String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    }

    private fun timestamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
