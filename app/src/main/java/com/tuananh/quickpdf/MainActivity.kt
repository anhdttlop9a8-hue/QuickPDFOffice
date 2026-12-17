package com.tuananh.quickpdf

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tuananh.quickpdf.databinding.ActivityMainBinding
import com.tuananh.quickpdf.engine.DocEntry
import com.tuananh.quickpdf.engine.DocumentRepository
import com.tuananh.quickpdf.engine.ImageProcessor
import com.tuananh.quickpdf.engine.OcrEngine
import com.tuananh.quickpdf.engine.PaperMode
import com.tuananh.quickpdf.engine.PdfPageImage
import com.tuananh.quickpdf.engine.PdfToPptxConverter
import com.tuananh.quickpdf.engine.PdfToolkit
import com.tuananh.quickpdf.engine.PdfWriter
import com.tuananh.quickpdf.engine.QualityMode
import com.tuananh.quickpdf.engine.ScanFilter
import com.tuananh.quickpdf.ui.BlurAnimator
import com.tuananh.quickpdf.ui.LegalDialogs
import com.tuananh.quickpdf.ui.LiquidTabBar
import com.tuananh.quickpdf.ui.PerspectiveCropView
import com.tuananh.quickpdf.ui.SignaturePadView
import com.tuananh.quickpdf.ui.SpringTouch
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

data class ScanPageItem(
    val uri: Uri,
    var rotation: Float = 0f,
    var filter: ScanFilter = ScanFilter.ORIGINAL,
    var cropCorners: FloatArray? = null,
    var previewThumb: Bitmap? = null
)

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val worker = Executors.newSingleThreadExecutor()

    // Tab 1: Document Library state
    private val allDocs = mutableListOf<DocEntry>()
    private val filteredDocs = mutableListOf<DocEntry>()
    private lateinit var docAdapter: DocLibraryAdapter
    private var selectedCategory = "Tất cả"
    private var searchQuery = ""

    // Tab 2: Create PDF & Scan state
    private val scanPages = mutableListOf<ScanPageItem>()
    private lateinit var scanAdapter: ScanPageAdapter
    private var paperMode = PaperMode.A4_PORTRAIT
    private var qualityMode = QualityMode.BALANCED
    private var cameraOutputUri: Uri? = null

    // Pending export file for SAF CREATE_DOCUMENT
    private var pendingExportFile: File? = null
    private var pendingExportMime: String = "application/pdf"

    private enum class PdfToolAction {
        PDF_TO_PPTX, SPLIT, PDF_TO_IMAGES, COMPRESS, SIGN_WATERMARK, ENCRYPT, OCR_PDF
    }
    private var activeToolAction: PdfToolAction? = null

    // Activity Result Launchers (Scoped Storage / Play Store Compliant)
    private val openAnyDocLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            persistReadGrant(uri)
            val entry = DocumentRepository.recordOpened(this, uri)
            refreshDocumentLibrary()
            launchDocumentViewer(entry.uri, entry.name, autoTranslate = false)
        }
    }

    private val translateAnyDocLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            persistReadGrant(uri)
            val entry = DocumentRepository.recordOpened(this, uri)
            refreshDocumentLibrary()
            launchDocumentViewer(entry.uri, entry.name, autoTranslate = true)
        }
    }

    private val pickImagesLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) addImagesToCreator(uris)
    }

    private val pickMultiplePdfsLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.size >= 2) runMergePdfs(uris)
        else if (uris.size == 1) toast("Hãy chọn ít nhất 2 tệp PDF để gộp")
    }

    private val pickSinglePdfLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val action = activeToolAction ?: return@registerForActivityResult
        if (uri == null) return@registerForActivityResult
        when (action) {
            PdfToolAction.PDF_TO_PPTX -> runPdfToPptx(uri)
            PdfToolAction.SPLIT -> promptSplitPdf(uri)
            PdfToolAction.PDF_TO_IMAGES -> promptPdfToImages(uri)
            PdfToolAction.COMPRESS -> promptCompressPdf(uri)
            PdfToolAction.SIGN_WATERMARK -> promptSignAndWatermark(uri)
            PdfToolAction.ENCRYPT -> promptEncryptPdf(uri)
            PdfToolAction.OCR_PDF -> runOcrOnPdf(uri)
        }
    }

    private val pickOcrImageLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runOcrOnImage(uri)
    }

    private val takePictureLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = cameraOutputUri
        if (ok && uri != null) {
            addImagesToCreator(listOf(uri), defaultFilter = ScanFilter.ENHANCED)
        }
    }

    private val cameraPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchCameraScan()
        else toast("Cần quyền Camera để chụp Scan tài liệu")
    }

    private val saveExportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { destUri ->
        val src = pendingExportFile
        if (destUri == null || src == null || !src.exists()) return@registerForActivityResult
        showProgress("Đang lưu tệp...")
        worker.execute {
            try {
                contentResolver.openOutputStream(destUri)?.use { out ->
                    src.inputStream().use { it.copyTo(out) }
                }
                runOnUiThread {
                    hideProgress()
                    showExportSuccessDialog(src, pendingExportMime)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    hideProgress()
                    toast("Lỗi lưu tệp: ${e.message}")
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.backdropHost.excludedOverlayIds = setOf(R.id.liquidTabBar, R.id.progressOverlay)

        setupRecyclerViews()
        setupNavigation()
        setupLibraryFilters()
        setupActions()
        attachSpringPhysics()
        refreshDocumentLibrary()

        LegalDialogs.ensureAccepted(this)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshDocumentLibrary()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onDestroy() {
        scanPages.forEach { it.previewThumb?.recycle() }
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun setupRecyclerViews() {
        docAdapter = DocLibraryAdapter()
        binding.rvDocLibrary.layoutManager = LinearLayoutManager(this)
        binding.rvDocLibrary.adapter = docAdapter

        scanAdapter = ScanPageAdapter()
        binding.rvScanPages.layoutManager = LinearLayoutManager(this)
        binding.rvScanPages.adapter = scanAdapter
    }

    private fun setupNavigation() {
        val tabViews = listOf(binding.tabReader, binding.tabCreate, binding.tabTools, binding.tabAbout)
        val titles = listOf("Tài liệu", "Tạo PDF", "Công cụ", "Thông tin")

        binding.liquidTabBar.setTabs(
            listOf(
                LiquidTabBar.TabSpec("Tài liệu", R.drawable.ic_tab_docs),
                LiquidTabBar.TabSpec("Tạo PDF", R.drawable.ic_tab_scan),
                LiquidTabBar.TabSpec("Công cụ", R.drawable.ic_tab_tools),
                LiquidTabBar.TabSpec("Thông tin", R.drawable.ic_tab_info)
            )
        ) { index ->
            binding.btnHeaderOpen.visibility = if (index == 0) View.VISIBLE else View.GONE
            binding.tvScreenTitle.apply {
                if (text != titles[index]) {
                    alpha = 0f
                    translationX = -8f
                    text = titles[index]
                    animate().alpha(1f).translationX(0f).setDuration(220L).start()
                }
            }
            tabViews.forEachIndexed { i, v ->
                if (i == index) {
                    if (v.visibility != View.VISIBLE) {
                        v.visibility = View.VISIBLE
                        SpringTouch.animatePageEnter(v)
                        if (i == 2) SpringTouch.animateStaggeredChildren(binding.toolsBentoContainer)
                        if (i == 3) SpringTouch.animateStaggeredChildren(binding.aboutContainer)
                    }
                } else {
                    v.visibility = View.GONE
                }
            }
        }
    }

    private fun setupLibraryFilters() {
        val chips = listOf(
            binding.filterAll to "Tất cả",
            binding.filterPdf to "PDF",
            binding.filterWord to "Word",
            binding.filterExcel to "Excel",
            binding.filterPpt to "PPT"
        )

        fun updateChipVisuals() {
            chips.forEach { (tv, cat) ->
                if (cat == selectedCategory) {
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
        }

        chips.forEach { (tv, cat) ->
            tv.setOnClickListener {
                selectedCategory = cat
                updateChipVisuals()
                applyLibraryFilter()
            }
        }

        binding.etSearchDocs.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim()?.lowercase().orEmpty()
                applyLibraryFilter()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun setupActions() {
        val openAny = View.OnClickListener {
            openAnyDocLauncher.launch(DOCUMENT_MIME_TYPES)
        }
        binding.btnHeaderOpen.setOnClickListener(openAny)
        binding.btnOpenAnyDoc.setOnClickListener(openAny)

        // Tab 2: Create PDF & Scan
        binding.btnPickPhotos.setOnClickListener {
            pickImagesLauncher.launch(arrayOf("image/*"))
        }
        binding.btnScanCamera.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                launchCameraScan()
            } else {
                cameraPermLauncher.launch(Manifest.permission.CAMERA)
            }
        }
        binding.chipPaper.setOnClickListener {
            val all = PaperMode.entries
            paperMode = all[(paperMode.ordinal + 1) % all.size]
            binding.chipPaper.text = "Khổ: ${paperMode.label}"
        }
        binding.chipQuality.setOnClickListener {
            val all = QualityMode.entries
            qualityMode = all[(qualityMode.ordinal + 1) % all.size]
            binding.chipQuality.text = "Chất lượng: ${qualityMode.label}"
        }
        binding.btnClearPages.setOnClickListener {
            scanPages.forEach { it.previewThumb?.recycle() }
            scanPages.clear()
            scanAdapter.notifyDataSetChanged()
            updateExportButtonLabel()
        }
        binding.btnExportPdf.setOnClickListener {
            if (scanPages.isEmpty()) {
                toast("Hãy chọn ảnh hoặc chụp Scan trước")
                return@setOnClickListener
            }
            exportScanPagesToPdf()
        }

        // Tab 3: Office Toolkit
        binding.toolAudioToDocx.setOnClickListener {
            startActivity(Intent(this, AudioToDocxActivity::class.java))
        }
        binding.toolTranslateDoc.setOnClickListener {
            translateAnyDocLauncher.launch(DOCUMENT_MIME_TYPES)
        }
        binding.toolPdfToPptx.setOnClickListener {
            activeToolAction = PdfToolAction.PDF_TO_PPTX
            pickSinglePdfLauncher.launch(arrayOf("application/pdf"))
        }
        binding.toolMergePdf.setOnClickListener {
            pickMultiplePdfsLauncher.launch(arrayOf("application/pdf"))
        }
        binding.toolSplitPdf.setOnClickListener {
            activeToolAction = PdfToolAction.SPLIT
            pickSinglePdfLauncher.launch(arrayOf("application/pdf"))
        }
        binding.toolPdfToImages.setOnClickListener {
            activeToolAction = PdfToolAction.PDF_TO_IMAGES
            pickSinglePdfLauncher.launch(arrayOf("application/pdf"))
        }
        binding.toolCompressPdf.setOnClickListener {
            activeToolAction = PdfToolAction.COMPRESS
            pickSinglePdfLauncher.launch(arrayOf("application/pdf"))
        }
        binding.toolSignWatermark.setOnClickListener {
            activeToolAction = PdfToolAction.SIGN_WATERMARK
            pickSinglePdfLauncher.launch(arrayOf("application/pdf"))
        }
        binding.toolEncryptPdf.setOnClickListener {
            activeToolAction = PdfToolAction.ENCRYPT
            pickSinglePdfLauncher.launch(arrayOf("application/pdf"))
        }
        binding.toolOcr.setOnClickListener {
            MaterialAlertDialogBuilder(this, R.style.Theme_QuickPDFOffice_Dialog)
                .setTitle("OCR Trích xuất chữ ngoại tuyến")
                .setItems(arrayOf("Chọn Ảnh (JPG/PNG)", "Chọn tệp PDF (tối đa 5 trang đầu)")) { _, which ->
                    if (which == 0) {
                        pickOcrImageLauncher.launch(arrayOf("image/*"))
                    } else {
                        activeToolAction = PdfToolAction.OCR_PDF
                        pickSinglePdfLauncher.launch(arrayOf("application/pdf"))
                    }
                }
                .show()
        }

        // Tab 4: Contact & Legal
        binding.btnContactPhone.setOnClickListener {
            startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:0355824060")))
        }
        binding.btnContactZalo.setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://zalo.me/0355824060")))
        }
        binding.btnContactEmail.setOnClickListener {
            val emailIntent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:anhdtt.lop9a8@gmail.com")).apply {
                putExtra(Intent.EXTRA_SUBJECT, "[QuickPDF Office] Hỗ trợ người dùng")
            }
            startActivity(Intent.createChooser(emailIntent, "Gửi Email tới Tuấn Anh"))
        }
        binding.btnShowTerms.setOnClickListener { LegalDialogs.showTermsDialog(this) }
        binding.btnShowPrivacy.setOnClickListener { LegalDialogs.showPrivacyDialog(this) }
    }

    private fun attachSpringPhysics() {
        listOf(
            binding.btnHeaderOpen, binding.btnOpenAnyDoc,
            binding.btnPickPhotos, binding.btnScanCamera,
            binding.btnExportPdf, binding.btnClearPages,
            binding.toolAudioToDocx,
            binding.btnContactPhone, binding.btnContactZalo, binding.btnContactEmail,
            binding.btnShowTerms, binding.btnShowPrivacy
        ).forEach { SpringTouch.attach(it) }
    }

    @Suppress("DEPRECATION")
    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return
                val entry = DocumentRepository.recordOpened(this, uri)
                refreshDocumentLibrary()
                launchDocumentViewer(entry.uri, entry.name, autoTranslate = false)
            }
            Intent.ACTION_SEND -> {
                val uri = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (uri != null) {
                    binding.liquidTabBar.selectTab(1, animate = false)
                    addImagesToCreator(listOf(uri))
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                if (!uris.isNullOrEmpty()) {
                    binding.liquidTabBar.selectTab(1, animate = false)
                    addImagesToCreator(uris)
                }
            }
        }
    }

    // ==================== TAB 1: DOCUMENT LIBRARY ====================

    private fun persistReadGrant(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
        }
    }

    private fun refreshDocumentLibrary() {
        allDocs.clear()
        allDocs.addAll(DocumentRepository.list(this))
        applyLibraryFilter()
    }

    private fun applyLibraryFilter() {
        filteredDocs.clear()
        filteredDocs.addAll(allDocs.filter { doc ->
            val catOk = selectedCategory == "Tất cả" || doc.category == selectedCategory
            val qOk = searchQuery.isEmpty() || doc.name.lowercase().contains(searchQuery)
            catOk && qOk
        })
        docAdapter.notifyDataSetChanged()
        val empty = filteredDocs.isEmpty()
        binding.readerEmptyState.visibility = if (empty) View.VISIBLE else View.GONE
        binding.rvDocLibrary.visibility = if (empty) View.GONE else View.VISIBLE
    }

    private fun launchDocumentViewer(uri: Uri, name: String, autoTranslate: Boolean) {
        val i = Intent(this, DocumentViewerActivity::class.java).apply {
            putExtra(DocumentViewerActivity.EXTRA_URI, uri.toString())
            putExtra(DocumentViewerActivity.EXTRA_NAME, name)
            putExtra(DocumentViewerActivity.EXTRA_AUTO_TRANSLATE, autoTranslate)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(i)
    }

    private fun showDocActionsSheet(entry: DocEntry) {
        val actions = mutableListOf("Mở đọc toàn màn hình", "Dịch Anh → Việt")
        if (entry.category == "PDF") actions.add("Chuyển đổi PDF → PPTX")
        actions.add("Chia sẻ tệp")
        actions.add("Xóa khỏi danh sách gần đây")

        MaterialAlertDialogBuilder(this, R.style.Theme_QuickPDFOffice_Dialog)
            .setTitle(entry.name)
            .setItems(actions.toTypedArray()) { _, which ->
                when (actions[which]) {
                    "Mở đọc toàn màn hình" -> launchDocumentViewer(entry.uri, entry.name, false)
                    "Dịch Anh → Việt" -> launchDocumentViewer(entry.uri, entry.name, true)
                    "Chuyển đổi PDF → PPTX" -> runPdfToPptx(entry.uri)
                    "Chia sẻ tệp" -> {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = contentResolver.getType(entry.uri) ?: "*/*"
                            putExtra(Intent.EXTRA_STREAM, entry.uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(Intent.createChooser(share, "Chia sẻ ${entry.name}"))
                    }
                    "Xóa khỏi danh sách gần đây" -> {
                        DocumentRepository.remove(this, entry.uriString)
                        refreshDocumentLibrary()
                    }
                }
            }
            .show()
    }

    // ==================== TAB 2: IMAGE -> PDF & SCAN ====================

    private fun launchCameraScan() {
        val dir = File(cacheDir, "scans").apply { mkdirs() }
        val file = File(dir, "scan_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        cameraOutputUri = uri
        takePictureLauncher.launch(uri)
    }

    private fun addImagesToCreator(uris: List<Uri>, defaultFilter: ScanFilter = ScanFilter.ORIGINAL) {
        showProgress("Đang nạp ${uris.size} ảnh...")
        worker.execute {
            val added = mutableListOf<ScanPageItem>()
            for (u in uris) {
                val thumb = ImageProcessor.decodeWithExif(this, u, 360)?.let {
                    if (defaultFilter != ScanFilter.ORIGINAL) {
                        val f = ImageProcessor.applyScanFilter(it, defaultFilter)
                        if (f !== it) it.recycle()
                        f
                    } else it
                }
                added.add(ScanPageItem(uri = u, filter = defaultFilter, previewThumb = thumb))
            }
            runOnUiThread {
                val start = scanPages.size
                scanPages.addAll(added)
                scanAdapter.notifyItemRangeInserted(start, added.size)
                updateExportButtonLabel()
                hideProgress()
            }
        }
    }

    private fun updateExportButtonLabel() {
        binding.btnExportPdf.text = "Xuất tệp PDF (${scanPages.size} trang)"
    }

    private fun openPerspectiveCropDialog(position: Int) {
        val item = scanPages.getOrNull(position) ?: return
        showProgress("Đang mở khung cắt 4 góc...")
        worker.execute {
            val raw = ImageProcessor.decodeWithExif(this, item.uri, 1200)
            val rotated = if (raw != null && item.rotation != 0f) {
                val r = ImageProcessor.rotate(raw, item.rotation)
                if (r !== raw) raw.recycle()
                r
            } else raw

            runOnUiThread {
                hideProgress()
                if (rotated == null) {
                    toast("Không đọc được ảnh")
                    return@runOnUiThread
                }
                val cropView = PerspectiveCropView(this).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        (resources.displayMetrics.heightPixels * 0.56f).toInt()
                    )
                    setImage(rotated, item.cropCorners)
                }
                MaterialAlertDialogBuilder(this, R.style.Theme_QuickPDFOffice_Dialog)
                    .setTitle("Cắt 4 góc tài liệu (Scan)")
                    .setView(cropView)
                    .setPositiveButton("Áp dụng") { d, _ ->
                        item.cropCorners = cropView.getNormalizedCorners()
                        refreshThumb(position)
                        d.dismiss()
                    }
                    .setNeutralButton("Đặt lại") { d, _ ->
                        item.cropCorners = null
                        refreshThumb(position)
                        d.dismiss()
                    }
                    .setNegativeButton("Hủy", null)
                    .show()
            }
        }
    }

    private fun refreshThumb(position: Int) {
        val item = scanPages.getOrNull(position) ?: return
        worker.execute {
            var bmp = ImageProcessor.decodeWithExif(this, item.uri, 420) ?: return@execute
            if (item.rotation != 0f) {
                val r = ImageProcessor.rotate(bmp, item.rotation)
                if (r !== bmp) bmp.recycle()
                bmp = r
            }
            item.cropCorners?.let { corners ->
                val c = ImageProcessor.perspectiveCrop(bmp, corners)
                if (c !== bmp) bmp.recycle()
                bmp = c
            }
            if (item.filter != ScanFilter.ORIGINAL) {
                val f = ImageProcessor.applyScanFilter(bmp, item.filter)
                if (f !== bmp) bmp.recycle()
                bmp = f
            }
            runOnUiThread {
                item.previewThumb?.recycle()
                item.previewThumb = bmp
                scanAdapter.notifyItemChanged(position)
            }
        }
    }

    private fun exportScanPagesToPdf() {
        val snapshot = scanPages.toList()
        showProgress("Đang tạo PDF (${snapshot.size} trang)...")
        worker.execute {
            try {
                val pages = mutableListOf<PdfPageImage>()
                snapshot.forEachIndexed { idx, item ->
                    runOnUiThread { binding.tvProgressLabel.text = "Đang xử lý trang ${idx + 1}/${snapshot.size}..." }
                    var bmp = ImageProcessor.decodeWithExif(this, item.uri, qualityMode.maxDim)
                        ?: return@forEachIndexed
                    if (item.rotation != 0f) {
                        val r = ImageProcessor.rotate(bmp, item.rotation)
                        if (r !== bmp) bmp.recycle()
                        bmp = r
                    }
                    item.cropCorners?.let { corners ->
                        val c = ImageProcessor.perspectiveCrop(bmp, corners)
                        if (c !== bmp) bmp.recycle()
                        bmp = c
                    }
                    if (item.filter != ScanFilter.ORIGINAL) {
                        val f = ImageProcessor.applyScanFilter(bmp, item.filter)
                        if (f !== bmp) bmp.recycle()
                        bmp = f
                    }
                    val jpeg = ImageProcessor.toJpegBytes(bmp, qualityMode.jpegQuality)
                    pages.add(PdfPageImage(jpeg, bmp.width, bmp.height, paperMode))
                    bmp.recycle()
                }
                val outFile = createExportTempFile("QuickPDF_${timestamp()}.pdf")
                FileOutputStream(outFile).use { PdfWriter.write(pages, it) }
                runOnUiThread {
                    hideProgress()
                    triggerSaveOrShare(outFile, "application/pdf")
                }
            } catch (e: Exception) {
                runOnUiThread {
                    hideProgress()
                    toast("Lỗi xuất PDF: ${e.message}")
                }
            }
        }
    }

    // ==================== TAB 3: PDF OFFICE TOOLKIT ====================

    private fun runPdfToPptx(pdfUri: Uri) {
        showProgress("Đang chuyển PDF → PPTX...")
        worker.execute {
            try {
                val baseName = queryDisplayName(pdfUri).substringBeforeLast('.')
                val outFile = createExportTempFile("${baseName}_QuickPDF.pptx")
                val slides = FileOutputStream(outFile).use { out ->
                    PdfToPptxConverter.convert(this, pdfUri, out) { done, total ->
                        runOnUiThread { binding.tvProgressLabel.text = "Đang tạo Slide $done/$total..." }
                    }
                }
                runOnUiThread {
                    hideProgress()
                    toast("Đã chuyển thành công $slides slide PPTX!")
                    triggerSaveOrShare(
                        outFile,
                        "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                    )
                }
            } catch (e: Exception) {
                runOnUiThread {
                    hideProgress()
                    toast("Lỗi chuyển PDF → PPTX: ${e.message}")
                }
            }
        }
    }

    private fun runMergePdfs(uris: List<Uri>) {
        showProgress("Đang gộp ${uris.size} tệp PDF...")
        worker.execute {
            try {
                val outFile = createExportTempFile("QuickPDF_Merged_${timestamp()}.pdf")
                FileOutputStream(outFile).use { out ->
                    PdfToolkit.mergePdfs(this, uris, out) { done, total ->
                        runOnUiThread { binding.tvProgressLabel.text = "Đang gộp trang $done/$total..." }
                    }
                }
                runOnUiThread {
                    hideProgress()
                    triggerSaveOrShare(outFile, "application/pdf")
                }
            } catch (e: Exception) {
                runOnUiThread {
                    hideProgress()
                    toast("Lỗi gộp PDF: ${e.message}")
                }
            }
        }
    }

    private fun promptSplitPdf(uri: Uri) {
        val total = try { PdfToolkit.getPageCount(this, uri) } catch (e: Exception) {
            toast("Không đọc được PDF: ${e.message}"); return
        }
        val input = EditText(this).apply {
            hint = "Ví dụ: 1-3, 5 (Tổng $total trang)"
            setTextColor(Color.parseColor("#0F172A"))
            setHintTextColor(Color.parseColor("#8A94A6"))
            setPadding(44, 32, 44, 32)
        }
        MaterialAlertDialogBuilder(this, R.style.Theme_QuickPDFOffice_Dialog)
            .setTitle("Tách / Trích xuất trang PDF ($total trang)")
            .setView(input)
            .setPositiveButton("Tách ngay") { _, _ ->
                val indices = PdfToolkit.parsePageRange(input.text.toString(), total)
                if (indices.isEmpty()) {
                    toast("Khoảng trang không hợp lệ")
                    return@setPositiveButton
                }
                showProgress("Đang tách ${indices.size} trang...")
                worker.execute {
                    try {
                        val outFile = createExportTempFile("QuickPDF_Split_${timestamp()}.pdf")
                        FileOutputStream(outFile).use { out ->
                            PdfToolkit.splitPdf(this, uri, indices, out) { d, t ->
                                runOnUiThread { binding.tvProgressLabel.text = "Đang xuất $d/$t..." }
                            }
                        }
                        runOnUiThread {
                            hideProgress()
                            triggerSaveOrShare(outFile, "application/pdf")
                        }
                    } catch (e: Exception) {
                        runOnUiThread { hideProgress(); toast("Lỗi tách PDF: ${e.message}") }
                    }
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun promptPdfToImages(uri: Uri) {
        MaterialAlertDialogBuilder(this, R.style.Theme_QuickPDFOffice_Dialog)
            .setTitle("Xuất PDF ra Ảnh (Pictures/QuickPDF)")
            .setItems(arrayOf("Định dạng JPG (nhẹ, nhanh)", "Định dạng PNG (sắc nét)")) { _, which ->
                val asPng = which == 1
                showProgress("Đang xuất trang PDF thành ảnh...")
                worker.execute {
                    try {
                        val saved = PdfToolkit.pdfToImages(this, uri, asPng) { d, t ->
                            runOnUiThread { binding.tvProgressLabel.text = "Đang lưu ảnh $d/$t..." }
                        }
                        runOnUiThread {
                            hideProgress()
                            toast("Đã lưu $saved ảnh vào Thư viện (Pictures/QuickPDF)")
                        }
                    } catch (e: Exception) {
                        runOnUiThread { hideProgress(); toast("Lỗi xuất ảnh: ${e.message}") }
                    }
                }
            }
            .show()
    }

    private fun promptCompressPdf(uri: Uri) {
        MaterialAlertDialogBuilder(this, R.style.Theme_QuickPDFOffice_Dialog)
            .setTitle("Nén PDF theo dung lượng mục tiêu")
            .setItems(arrayOf("Dưới 2 MB (nộp hồ sơ online)", "Dưới 5 MB (cân bằng nét)", "Siêu nén (< 1 MB)")) { _, which ->
                val targetMb = when (which) {
                    0 -> 1.8f
                    1 -> 4.6f
                    else -> 0.9f
                }
                showProgress("Đang nén PDF (< ${targetMb}MB)...")
                worker.execute {
                    try {
                        val outFile = createExportTempFile("QuickPDF_Compressed_${timestamp()}.pdf")
                        FileOutputStream(outFile).use { out ->
                            PdfToolkit.compressPdf(this, uri, targetMb, out) { d, t ->
                                runOnUiThread { binding.tvProgressLabel.text = "Đang nén trang $d/$t..." }
                            }
                        }
                        val kb = outFile.length() / 1024
                        runOnUiThread {
                            hideProgress()
                            toast("Đã nén xong: ${kb} KB")
                            triggerSaveOrShare(outFile, "application/pdf")
                        }
                    } catch (e: Exception) {
                        runOnUiThread { hideProgress(); toast("Lỗi nén PDF: ${e.message}") }
                    }
                }
            }
            .show()
    }

    private fun promptSignAndWatermark(uri: Uri) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 20, 36, 12)
        }
        val etWatermark = EditText(this).apply {
            hint = "Chữ Watermark (vd: BẢN SAO ĐỐI CHIẾU)"
            setTextColor(Color.parseColor("#0F172A"))
            setHintTextColor(Color.parseColor("#8A94A6"))
        }
        val labelSig = TextView(this).apply {
            text = "Ký tên tay ở khung bên dưới (tùy chọn):"
            setTextColor(Color.parseColor("#5B6678"))
            setPadding(0, 16, 0, 8)
        }
        val sigPad = SignaturePadView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (180 * resources.displayMetrics.density).toInt()
            )
        }
        val cbLastOnly = CheckBox(this).apply {
            text = "Chỉ đóng chữ ký ở trang cuối"
            isChecked = true
            setTextColor(Color.parseColor("#0F172A"))
        }
        container.addView(etWatermark)
        container.addView(labelSig)
        container.addView(sigPad)
        container.addView(cbLastOnly)

        MaterialAlertDialogBuilder(this, R.style.Theme_QuickPDFOffice_Dialog)
            .setTitle("Ký tên & Đóng dấu Watermark")
            .setView(container)
            .setPositiveButton("Áp dụng & Xuất") { _, _ ->
                val wm = etWatermark.text.toString().trim().ifEmpty { null }
                val sigBmp = sigPad.exportBitmap()
                if (wm == null && sigBmp == null) {
                    toast("Hãy nhập Watermark hoặc vẽ chữ ký")
                    return@setPositiveButton
                }
                showProgress("Đang đóng dấu & ký PDF...")
                worker.execute {
                    try {
                        val outFile = createExportTempFile("QuickPDF_Signed_${timestamp()}.pdf")
                        FileOutputStream(outFile).use { out ->
                            PdfToolkit.signAndWatermarkPdf(
                                this, uri, wm, sigBmp, cbLastOnly.isChecked, out
                            ) { d, t ->
                                runOnUiThread { binding.tvProgressLabel.text = "Đang xử lý trang $d/$t..." }
                            }
                        }
                        sigBmp?.recycle()
                        runOnUiThread {
                            hideProgress()
                            triggerSaveOrShare(outFile, "application/pdf")
                        }
                    } catch (e: Exception) {
                        sigBmp?.recycle()
                        runOnUiThread { hideProgress(); toast("Lỗi ký PDF: ${e.message}") }
                    }
                }
            }
            .setNeutralButton("Xóa nét ký") { _, _ -> sigPad.clear() }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun promptEncryptPdf(uri: Uri) {
        val input = EditText(this).apply {
            hint = "Nhập mật khẩu bảo vệ tệp PDF"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(Color.parseColor("#0F172A"))
            setHintTextColor(Color.parseColor("#8A94A6"))
            setPadding(44, 32, 44, 32)
        }
        MaterialAlertDialogBuilder(this, R.style.Theme_QuickPDFOffice_Dialog)
            .setTitle("Khóa mật khẩu PDF (RC4-128)")
            .setView(input)
            .setPositiveButton("Mã hóa ngay") { _, _ ->
                val pwd = input.text.toString()
                if (pwd.length < 3) {
                    toast("Mật khẩu cần ít nhất 3 ký tự")
                    return@setPositiveButton
                }
                showProgress("Đang mã hóa PDF...")
                worker.execute {
                    try {
                        val outFile = createExportTempFile("QuickPDF_Locked_${timestamp()}.pdf")
                        FileOutputStream(outFile).use { out ->
                            PdfToolkit.encryptPdf(this, uri, pwd, out) { d, t ->
                                runOnUiThread { binding.tvProgressLabel.text = "Đang mã hóa trang $d/$t..." }
                            }
                        }
                        runOnUiThread {
                            hideProgress()
                            toast("Đã khóa mật khẩu thành công!")
                            triggerSaveOrShare(outFile, "application/pdf")
                        }
                    } catch (e: Exception) {
                        runOnUiThread { hideProgress(); toast("Lỗi mã hóa: ${e.message}") }
                    }
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun runOcrOnImage(uri: Uri) {
        showProgress("Đang nhận diện chữ (OCR ngoại tuyến)...")
        worker.execute {
            OcrEngine.recognizeImageUri(this, uri,
                onSuccess = { text -> runOnUiThread { hideProgress(); showOcrResultDialog(text) } },
                onError = { e -> runOnUiThread { hideProgress(); toast("Lỗi OCR: ${e.message}") } }
            )
        }
    }

    private fun runOcrOnPdf(uri: Uri) {
        showProgress("Đang nhận diện chữ từ PDF...")
        worker.execute {
            OcrEngine.recognizePdfFirstPages(this, uri, 5,
                onSuccess = { text -> runOnUiThread { hideProgress(); showOcrResultDialog(text) } },
                onError = { e -> runOnUiThread { hideProgress(); toast("Lỗi OCR PDF: ${e.message}") } }
            )
        }
    }

    private fun showOcrResultDialog(text: String) {
        MaterialAlertDialogBuilder(this, R.style.Theme_QuickPDFOffice_Dialog)
            .setTitle("Kết quả OCR ngoại tuyến")
            .setMessage(text)
            .setPositiveButton("Sao chép") { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("QuickPDF OCR", text))
                toast("Đã sao chép văn bản!")
            }
            .setNeutralButton("Chia sẻ") { _, _ ->
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                startActivity(Intent.createChooser(share, "Chia sẻ nội dung OCR"))
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    // ==================== EXPORT / SHARE HELPERS ====================

    private fun createExportTempFile(name: String): File {
        val dir = File(cacheDir, "exports").apply { mkdirs() }
        return File(dir, name)
    }

    private fun triggerSaveOrShare(file: File, mime: String) {
        pendingExportFile = file
        pendingExportMime = mime
        MaterialAlertDialogBuilder(this, R.style.Theme_QuickPDFOffice_Dialog)
            .setTitle("Xuất tệp thành công")
            .setMessage("Tệp: ${file.name}\nDung lượng: ${file.length() / 1024} KB\n\nBạn muốn lưu vào máy hay chia sẻ ngay?")
            .setPositiveButton("Lưu vào máy") { _, _ ->
                saveExportLauncher.launch(file.name)
            }
            .setNeutralButton("Chia sẻ ngay") { _, _ ->
                shareExportFile(file, mime)
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun showExportSuccessDialog(file: File, mime: String) {
        MaterialAlertDialogBuilder(this, R.style.Theme_QuickPDFOffice_Dialog)
            .setTitle("Đã lưu tệp thành công")
            .setMessage("Tệp ${file.name} đã được lưu vào thư mục bạn chọn.")
            .setPositiveButton("Chia sẻ") { _, _ -> shareExportFile(file, mime) }
            .setNegativeButton("Xong", null)
            .show()
    }

    private fun shareExportFile(file: File, mime: String) {
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Chia sẻ ${file.name}"))
    }

    private fun queryDisplayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return c.getString(idx) ?: "TaiLieu"
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "TaiLieu"
    }

    private fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    private fun showProgress(label: String) {
        binding.tvProgressLabel.text = label
        binding.progressOverlay.visibility = View.VISIBLE
        BlurAnimator.animateBlur(binding.rootContent, 24f)
    }

    private fun hideProgress() {
        binding.progressOverlay.visibility = View.GONE
        BlurAnimator.animateBlur(binding.rootContent, 0f)
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    // ==================== ADAPTERS ====================

    private inner class DocLibraryAdapter : RecyclerView.Adapter<DocLibraryAdapter.VH>() {

        private val fmt = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val tvBadge: TextView = view.findViewById(R.id.tvDocExtBadge)
            val tvName: TextView = view.findViewById(R.id.tvDocName)
            val tvMeta: TextView = view.findViewById(R.id.tvDocMeta)
            val btnMore: TextView = view.findViewById(R.id.btnDocMore)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_doc_file, parent, false)
            return VH(v)
        }

        override fun getItemCount(): Int = filteredDocs.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val doc = filteredDocs[position]
            holder.tvName.text = doc.name
            val extLabel = doc.ext.uppercase().ifEmpty { "DOC" }.take(4)
            holder.tvBadge.text = extLabel

            val (badgeBg, badgeColor) = when (doc.category) {
                "PDF" -> R.drawable.icon_badge_rose to R.color.accent_rose
                "Word" -> R.drawable.icon_badge_cyan to R.color.ios_blue
                "Excel" -> R.drawable.icon_badge_emerald to R.color.accent_emerald
                "PPT" -> R.drawable.icon_badge_amber to R.color.accent_amber
                else -> R.drawable.icon_badge_indigo to R.color.accent_indigo
            }
            holder.tvBadge.setBackgroundResource(badgeBg)
            holder.tvBadge.setTextColor(ContextCompat.getColor(this@MainActivity, badgeColor))

            val sizePart = doc.readableSize().let { if (it.isNotEmpty()) " • $it" else "" }
            val timePart = if (doc.lastOpenedMs > 0L) " • ${fmt.format(Date(doc.lastOpenedMs))}" else ""
            holder.tvMeta.text = "${doc.category}$sizePart$timePart"

            holder.itemView.setOnClickListener {
                launchDocumentViewer(doc.uri, doc.name, autoTranslate = false)
            }
            holder.itemView.setOnLongClickListener {
                showDocActionsSheet(doc)
                true
            }
            holder.btnMore.setOnClickListener {
                showDocActionsSheet(doc)
            }
        }
    }

    private inner class ScanPageAdapter : RecyclerView.Adapter<ScanPageAdapter.VH>() {

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val ivThumb: ImageView = view.findViewById(R.id.ivThumb)
            val tvTitle: TextView = view.findViewById(R.id.tvPageTitle)
            val tvMeta: TextView = view.findViewById(R.id.tvPageMeta)
            val btnRotate: TextView = view.findViewById(R.id.btnRotate)
            val btnFilter: TextView = view.findViewById(R.id.btnFilter)
            val btnCrop: TextView = view.findViewById(R.id.btnCrop)
            val btnRemove: TextView = view.findViewById(R.id.btnRemove)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_scan_page, parent, false)
            return VH(v)
        }

        override fun getItemCount(): Int = scanPages.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = scanPages[position]
            holder.tvTitle.text = "Trang ${position + 1}"
            val cropTag = if (item.cropCorners != null) " • Đã cắt 4 góc" else ""
            holder.tvMeta.text = "Lọc: ${item.filter.label}$cropTag"
            holder.ivThumb.setImageBitmap(item.previewThumb)

            holder.btnRotate.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                scanPages[pos].rotation = (scanPages[pos].rotation + 90f) % 360f
                refreshThumb(pos)
            }
            holder.btnFilter.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                val all = ScanFilter.entries
                val next = all[(scanPages[pos].filter.ordinal + 1) % all.size]
                scanPages[pos].filter = next
                refreshThumb(pos)
            }
            holder.btnCrop.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) openPerspectiveCropDialog(pos)
            }
            holder.btnRemove.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                scanPages[pos].previewThumb?.recycle()
                scanPages.removeAt(pos)
                notifyItemRemoved(pos)
                notifyItemRangeChanged(pos, scanPages.size)
                updateExportButtonLabel()
            }
        }
    }

    companion object {
        private val DOCUMENT_MIME_TYPES = arrayOf(
            "application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/msword",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-excel",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/vnd.ms-powerpoint",
            "text/plain",
            "text/csv",
            "text/markdown",
            "*/*"
        )
    }
}
