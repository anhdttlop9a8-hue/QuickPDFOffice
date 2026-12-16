package com.tuananh.quickpdf.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class TranslatedPair(
    val sourceEn: String,
    val targetVi: String
)

/**
 * Full Document Translator: English -> Vietnamese using Google ML Kit Neural Translation.
 * Supports PDF (via on-device OCR), DOCX, XLSX, PPTX, CSV, and TXT.
 * Also exports translated Vietnamese content cleanly into an A4 PDF with full Unicode diacritics.
 */
object DocumentTranslator {

    fun translateDocument(
        context: Context,
        uri: Uri,
        fileName: String,
        onStatus: (String) -> Unit
    ): List<TranslatedPair> {
        onStatus("Đang trích xuất nội dung từ $fileName...")
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val mime = context.contentResolver.getType(uri) ?: ""

        val paragraphs: List<String> = if (ext == "pdf" || mime == "application/pdf") {
            extractPdfTextSync(context, uri, maxPages = 10)
        } else {
            OfficeDocumentParser.extractPlainParagraphs(context, uri, fileName)
        }.map { it.trim() }.filter { it.isNotEmpty() }

        require(paragraphs.isNotEmpty()) { "Không tìm thấy văn bản tiếng Anh nào trong tệp này" }

        // Group short lines into clean translation chunks (<= 500 chars) for accurate neural context
        val chunks = mutableListOf<String>()
        val buf = StringBuilder()
        for (p in paragraphs) {
            if (buf.length + p.length + 1 > 480 && buf.isNotEmpty()) {
                chunks.add(buf.toString().trim())
                buf.setLength(0)
            }
            if (buf.isNotEmpty()) buf.append("\n")
            buf.append(p)
        }
        if (buf.isNotEmpty()) chunks.add(buf.toString().trim())

        val options = TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ENGLISH)
            .setTargetLanguage(TranslateLanguage.VIETNAMESE)
            .build()
        val translator = Translation.getClient(options)

        try {
            onStatus("Đang kiểm tra / tải gói dịch Anh – Việt...")
            val dlLatch = CountDownLatch(1)
            val dlError = AtomicReference<Exception?>(null)
            val conditions = DownloadConditions.Builder().build()
            translator.downloadModelIfNeeded(conditions)
                .addOnSuccessListener { dlLatch.countDown() }
                .addOnFailureListener { e -> dlError.set(e); dlLatch.countDown() }

            if (!dlLatch.await(120, TimeUnit.SECONDS)) {
                throw IllegalStateException("Quá thời gian tải gói ngôn ngữ Anh – Việt. Hãy kiểm tra kết nối mạng lần đầu.")
            }
            dlError.get()?.let {
                throw IllegalStateException("Cần kết nối mạng lần đầu để tải gói dịch Anh – Việt (~30MB): ${it.message}")
            }

            val results = mutableListOf<TranslatedPair>()
            chunks.forEachIndexed { idx, chunk ->
                onStatus("Đang dịch Anh → Việt (${idx + 1}/${chunks.size})...")
                val latch = CountDownLatch(1)
                val outRef = AtomicReference<String?>(null)
                val errRef = AtomicReference<Exception?>(null)
                translator.translate(chunk)
                    .addOnSuccessListener { translated -> outRef.set(translated); latch.countDown() }
                    .addOnFailureListener { e -> errRef.set(e); latch.countDown() }
                latch.await(30, TimeUnit.SECONDS)
                errRef.get()?.let { throw it }
                results.add(TranslatedPair(chunk, outRef.get() ?: chunk))
            }
            return results
        } finally {
            translator.close()
        }
    }

    private fun extractPdfTextSync(context: Context, uri: Uri, maxPages: Int): List<String> {
        val latch = CountDownLatch(1)
        val outRef = AtomicReference<String>("")
        val errRef = AtomicReference<Exception?>(null)
        OcrEngine.recognizePdfFirstPages(
            context, uri, maxPages,
            onSuccess = { text -> outRef.set(text); latch.countDown() },
            onError = { e -> errRef.set(e); latch.countDown() }
        )
        latch.await(90, TimeUnit.SECONDS)
        errRef.get()?.let { throw it }
        return outRef.get().lines().map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun buildTranslatedHtml(fileName: String, pairs: List<TranslatedPair>, bilingual: Boolean): String {
        val body = StringBuilder()
        body.append("<div class='paper'>")
        pairs.forEach { pair ->
            val viHtml = esc(pair.targetVi).replace("\n", "<br/>")
            if (bilingual) {
                val enHtml = esc(pair.sourceEn).replace("\n", "<br/>")
                body.append("<div class='bilingual-block'>")
                body.append("<div class='src-en'>$enHtml</div>")
                body.append("<div class='dst-vi'>$viHtml</div>")
                body.append("</div>")
            } else {
                body.append("<p>$viHtml</p>")
            }
        }
        body.append("</div>")
        return OfficeDocumentParser.wrapDaylightHtml(
            title = fileName,
            badge = if (bilingual) "SONG NGỮ ANH – VIỆT" else "BẢN DỊCH TIẾNG VIỆT",
            body = body.toString()
        )
    }

    /**
     * Renders translated Vietnamese paragraphs onto crisp A4 pages with full Unicode diacritics
     * and writes a genuine PDF via PdfWriter.
     */
    fun exportVietnamesePdf(
        title: String,
        pairs: List<TranslatedPair>,
        output: OutputStream
    ) {
        val pageW = 1240
        val pageH = 1754
        val marginX = 96
        val marginY = 104
        val contentW = pageW - marginX * 2

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 36f
            isFakeBoldText = true
        }
        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1E293B")
            textSize = 26f
        }
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            textSize = 18f
        }

        val pdfPages = mutableListOf<PdfPageImage>()
        var bmp = Bitmap.createBitmap(pageW, pageH, Bitmap.Config.ARGB_8888)
        var canvas = Canvas(bmp).apply { drawColor(Color.WHITE) }
        var curY = marginY.toFloat()
        var pageNum = 1

        fun finishCurrentPage() {
            canvas.drawText(
                "Trang $pageNum • Dịch bởi QuickPDF Office (Tuấn Anh)",
                marginX.toFloat(),
                (pageH - 46).toFloat(),
                footerPaint
            )
            val jpeg = ImageProcessor.toJpegBytes(bmp, 88)
            pdfPages.add(PdfPageImage(jpeg, pageW, pageH, PaperMode.A4_PORTRAIT))
            bmp.recycle()
        }

        fun newPage() {
            finishCurrentPage()
            pageNum++
            bmp = Bitmap.createBitmap(pageW, pageH, Bitmap.Config.ARGB_8888)
            canvas = Canvas(bmp).apply { drawColor(Color.WHITE) }
            curY = marginY.toFloat()
        }

        // Draw title header on page 1
        val titleLayout = StaticLayout.Builder
            .obtain("Bản dịch Tiếng Việt: $title", 0, "Bản dịch Tiếng Việt: $title".length, titlePaint, contentW)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(6f, 1.15f)
            .build()
        canvas.save()
        canvas.translate(marginX.toFloat(), curY)
        titleLayout.draw(canvas)
        canvas.restore()
        curY += titleLayout.height + 34f

        for (pair in pairs) {
            val text = pair.targetVi
            val layout = StaticLayout.Builder
                .obtain(text, 0, text.length, bodyPaint, contentW)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(8f, 1.25f)
                .build()

            if (curY + layout.height > pageH - marginY - 40) {
                newPage()
            }
            canvas.save()
            canvas.translate(marginX.toFloat(), curY)
            layout.draw(canvas)
            canvas.restore()
            curY += layout.height + 24f
        }

        finishCurrentPage()
        PdfWriter.write(pdfPages, output)
    }

    private fun esc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
}
