package com.tuananh.quickpdf

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.webkit.WebSettings
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tuananh.quickpdf.databinding.ActivityDocumentViewerBinding
import com.tuananh.quickpdf.engine.DocumentTranslator
import com.tuananh.quickpdf.engine.OfficeDocumentParser
import com.tuananh.quickpdf.engine.PdfToolkit
import com.tuananh.quickpdf.engine.TranslatedPair
import com.tuananh.quickpdf.ui.BlurAnimator
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

/**
 * Dedicated Full-Screen Document Reader Activity (like Apple Files / Adobe Reader / WPS).
 * Features:
 *  - Pinch-to-Zoom & Double-Tap Zoom PDF reader with floating page counter
 *  - Clean Daylight Paper Office viewer (DOCX, XLSX, PPTX, CSV, TXT)
 *  - Auto-hiding iOS 26 Liquid Glass top/bottom toolbars on tap
 *  - Built-in English -> Vietnamese Document Translation (bilingual toggle + Export to Vietnamese PDF)
 */
class DocumentViewerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDocumentViewerBinding
    private val worker = Executors.newSingleThreadExecutor()

    private lateinit var docUri: Uri
    private var docName: String = "Tài liệu"
    private var isPdf: Boolean = false
    private var chromeVisible = true

    private var pdfPfd: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null
    private var pdfPagesCount = 0

    // Translation state
    private var translatedPairs: List<TranslatedPair>? = null
    private var showingTranslation = false
    private var bilingualMode = true
    private var pendingTranslatedPdf: File? = null

    private val saveTranslatedLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { destUri ->
            val src = pendingTranslatedPdf
            if (destUri == null || src == null || !src.exists()) return@registerForActivityResult
            setLoading(true, "Đang lưu bản dịch PDF...")
            worker.execute {
                try {
                    contentResolver.openOutputStream(destUri)?.use { out ->
                        src.inputStream().use { it.copyTo(out) }
                    }
                    runOnUiThread {
                        setLoading(false)
                        Toast.makeText(this, "Đã lưu bản dịch PDF thành công!", Toast.LENGTH_SHORT).show()
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        setLoading(false)
                        Toast.makeText(this, "Lỗi lưu PDF: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityDocumentViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.viewerBackdropHost.excludedOverlayIds = setOf(
            R.id.topGlassBar, R.id.bottomGlassPill, R.id.viewerLoadingOverlay
        )
        binding.topGlassBar.useLiveOverlayBackdrop = true
        binding.bottomGlassPill.useLiveOverlayBackdrop = true
        binding.topGlassBar.cornerRadiusDp = 26f
        binding.bottomGlassPill.cornerRadiusDp = 22f

        val uriStr = intent.getStringExtra(EXTRA_URI)
        if (uriStr.isNullOrBlank()) {
            finish()
            return
        }
        docUri = Uri.parse(uriStr)
        docName = intent.getStringExtra(EXTRA_NAME) ?: "Tài liệu"
        val autoTranslate = intent.getBooleanExtra(EXTRA_AUTO_TRANSLATE, false)

        val ext = docName.substringAfterLast('.', "").lowercase()
        val mime = contentResolver.getType(docUri) ?: ""
        isPdf = ext == "pdf" || mime == "application/pdf"

        binding.tvViewerTitle.text = docName
        binding.tvViewerBadge.text = ext.uppercase().ifEmpty { if (isPdf) "PDF" else "OFFICE" }

        setupWebView()
        setupControls()
        loadDocument(autoTranslate)
    }

    override fun onDestroy() {
        try { pdfRenderer?.close() } catch (_: Exception) {}
        try { pdfPfd?.close() } catch (_: Exception) {}
        worker.shutdownNow()
        super.onDestroy()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        binding.wvFullOffice.apply {
            setBackgroundColor(0x00000000)
            settings.javaScriptEnabled = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            settings.allowFileAccess = false
            setOnScrollChangeListener { _, _, _, _, _ ->
                binding.viewerBackdropHost.invalidate()
                binding.topGlassBar.invalidate()
                binding.bottomGlassPill.invalidate()
            }
        }
    }

    private fun setupControls() {
        binding.btnViewerBack.setOnClickListener { finish() }

        binding.btnViewerShare.setOnClickListener {
            val fileToShare = pendingTranslatedPdf
            if (showingTranslation && fileToShare != null && fileToShare.exists()) {
                val shareUri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", fileToShare)
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "application/pdf"
                    putExtra(Intent.EXTRA_STREAM, shareUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(share, "Chia sẻ bản dịch"))
            } else {
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = contentResolver.getType(docUri) ?: "*/*"
                    putExtra(Intent.EXTRA_STREAM, docUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(share, "Chia sẻ $docName"))
            }
        }

        binding.pdfZoomContainer.onSingleTap = { toggleChrome() }

        binding.btnViewerTranslate.setOnClickListener {
            if (showingTranslation) {
                // Switch back to original document
                showingTranslation = false
                binding.btnViewerTranslate.text = "Dịch EN→VI"
                binding.btnToggleBilingual.visibility = View.GONE
                binding.btnSaveTranslatedPdf.visibility = View.GONE
                if (isPdf) {
                    binding.wvFullOffice.visibility = View.GONE
                    binding.pdfZoomContainer.visibility = View.VISIBLE
                    binding.tvPageCounter.text = "Trang 1 / $pdfPagesCount"
                } else {
                    loadOfficeHtml()
                }
            } else if (translatedPairs != null) {
                showTranslatedView(translatedPairs!!)
            } else {
                runTranslation()
            }
        }

        binding.btnToggleBilingual.setOnClickListener {
            bilingualMode = !bilingualMode
            binding.btnToggleBilingual.text = if (bilingualMode) "Song ngữ" else "Chỉ Tiếng Việt"
            translatedPairs?.let { showTranslatedView(it) }
        }

        binding.btnSaveTranslatedPdf.setOnClickListener {
            val pairs = translatedPairs ?: return@setOnClickListener
            setLoading(true, "Đang xuất bản dịch ra PDF...")
            worker.execute {
                try {
                    val dir = File(cacheDir, "exports").apply { mkdirs() }
                    val base = docName.substringBeforeLast('.')
                    val out = File(dir, "${base}_VI.pdf")
                    FileOutputStream(out).use { os ->
                        DocumentTranslator.exportVietnamesePdf(docName, pairs, os)
                    }
                    pendingTranslatedPdf = out
                    runOnUiThread {
                        setLoading(false)
                        saveTranslatedLauncher.launch(out.name)
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        setLoading(false)
                        Toast.makeText(this, "Lỗi xuất PDF dịch: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun toggleChrome() {
        chromeVisible = !chromeVisible
        val topY = if (chromeVisible) 0f else -220f
        val botY = if (chromeVisible) 0f else 220f
        val alpha = if (chromeVisible) 1f else 0f
        binding.topGlassBar.animate()
            .translationY(topY).alpha(alpha)
            .setDuration(240L).setInterpolator(DecelerateInterpolator()).start()
        binding.bottomGlassPill.animate()
            .translationY(botY).alpha(alpha)
            .setDuration(240L).setInterpolator(DecelerateInterpolator()).start()
    }

    private fun loadDocument(autoTranslate: Boolean) {
        if (isPdf) {
            setLoading(true, "Đang mở PDF...")
            worker.execute {
                try {
                    val pfd = PdfToolkit.openPdfDescriptor(this, docUri)
                    val renderer = PdfRenderer(pfd)
                    val total = renderer.pageCount
                    val previewMax = minOf(total, 50)
                    val bitmaps = mutableListOf<Bitmap>()
                    for (i in 0 until previewMax) {
                        bitmaps.add(PdfToolkit.renderPage(renderer, i, 1.85f))
                    }
                    runOnUiThread {
                        pdfPfd = pfd
                        pdfRenderer = renderer
                        pdfPagesCount = bitmaps.size
                        binding.wvFullOffice.visibility = View.GONE
                        binding.pdfZoomContainer.visibility = View.VISIBLE
                        val lm = LinearLayoutManager(this)
                        binding.rvFullPdf.layoutManager = lm
                        binding.rvFullPdf.adapter = FullPdfAdapter(bitmaps)
                        binding.rvFullPdf.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                                binding.viewerBackdropHost.invalidate()
                                binding.topGlassBar.invalidate()
                                binding.bottomGlassPill.invalidate()
                                val first = lm.findFirstVisibleItemPosition()
                                if (first >= 0 && !showingTranslation) {
                                    binding.tvPageCounter.text = "Trang ${first + 1} / $pdfPagesCount"
                                }
                            }
                        })
                        binding.tvPageCounter.text = "Trang 1 / $pdfPagesCount"
                        setLoading(false)
                        if (autoTranslate) runTranslation()
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        setLoading(false)
                        Toast.makeText(this, "Không thể mở PDF: ${e.message}", Toast.LENGTH_LONG).show()
                        finish()
                    }
                }
            }
        } else {
            loadOfficeHtml(autoTranslate)
        }
    }

    private fun loadOfficeHtml(autoTranslate: Boolean = false) {
        setLoading(true, "Đang mở $docName...")
        worker.execute {
            val html = OfficeDocumentParser.parseToHtml(this, docUri, docName)
            runOnUiThread {
                binding.pdfZoomContainer.visibility = View.GONE
                binding.wvFullOffice.visibility = View.VISIBLE
                binding.wvFullOffice.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
                binding.tvPageCounter.text = binding.tvViewerBadge.text
                setLoading(false)
                if (autoTranslate) runTranslation()
            }
        }
    }

    private fun runTranslation() {
        setLoading(true, "Đang chuẩn bị dịch Anh → Việt...")
        worker.execute {
            try {
                val pairs = DocumentTranslator.translateDocument(this, docUri, docName) { status ->
                    runOnUiThread { binding.tvViewerLoading.text = status }
                }
                translatedPairs = pairs
                runOnUiThread {
                    setLoading(false)
                    showTranslatedView(pairs)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    setLoading(false)
                    Toast.makeText(this, "Lỗi dịch: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showTranslatedView(pairs: List<TranslatedPair>) {
        showingTranslation = true
        binding.btnViewerTranslate.text = "Xem bản gốc"
        binding.btnToggleBilingual.visibility = View.VISIBLE
        binding.btnToggleBilingual.text = if (bilingualMode) "Song ngữ" else "Chỉ Tiếng Việt"
        binding.btnSaveTranslatedPdf.visibility = View.VISIBLE
        binding.tvPageCounter.text = "${pairs.size} đoạn"

        val html = DocumentTranslator.buildTranslatedHtml(docName, pairs, bilingualMode)
        binding.pdfZoomContainer.visibility = View.GONE
        binding.wvFullOffice.visibility = View.VISIBLE
        binding.wvFullOffice.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
    }

    private fun setLoading(loading: Boolean, message: String = "") {
        if (loading) {
            binding.tvViewerLoading.text = message
            binding.viewerLoadingOverlay.visibility = View.VISIBLE
            BlurAnimator.animateBlur(binding.viewerCanvas, 24f)
        } else {
            binding.viewerLoadingOverlay.visibility = View.GONE
            BlurAnimator.animateBlur(binding.viewerCanvas, 0f)
        }
    }

    private class FullPdfAdapter(private val pages: List<Bitmap>) :
        RecyclerView.Adapter<FullPdfAdapter.VH>() {

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val ivPage: ImageView = view.findViewById(R.id.ivPdfPage)
            val tvNum: TextView = view.findViewById(R.id.tvPdfPageNum)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_pdf_page, parent, false)
            return VH(v)
        }

        override fun getItemCount(): Int = pages.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.ivPage.setImageBitmap(pages[position])
            holder.tvNum.text = "Trang ${position + 1} / ${pages.size}"
        }
    }

    companion object {
        const val EXTRA_URI = "extra_uri"
        const val EXTRA_NAME = "extra_name"
        const val EXTRA_AUTO_TRANSLATE = "extra_auto_translate"
    }
}
