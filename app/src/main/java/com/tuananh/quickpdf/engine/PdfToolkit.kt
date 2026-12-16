package com.tuananh.quickpdf.engine

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import kotlin.math.roundToInt

object PdfToolkit {

    fun openPdfDescriptor(context: Context, uri: Uri): ParcelFileDescriptor {
        val direct = try {
            context.contentResolver.openFileDescriptor(uri, "r")
        } catch (_: Exception) {
            null
        }
        if (direct != null) return direct

        // Fallback: copy stream to temp cache file for PdfRenderer
        val tmp = File(context.cacheDir, "tmp_pdf_${System.currentTimeMillis()}.pdf")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tmp).use { output -> input.copyTo(output) }
        } ?: throw IllegalStateException("Không thể mở tệp PDF")
        return ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    fun getPageCount(context: Context, uri: Uri): Int {
        openPdfDescriptor(context, uri).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                return renderer.pageCount
            }
        }
    }

    fun renderPage(renderer: PdfRenderer, pageIndex: Int, scale: Float = 2.0f): Bitmap {
        renderer.openPage(pageIndex).use { page ->
            val w = (page.width * scale).roundToInt().coerceIn(300, 2400)
            val h = (page.height * scale).roundToInt().coerceIn(300, 3200)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(bmp).drawColor(Color.WHITE)
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bmp
        }
    }

    fun mergePdfs(
        context: Context,
        uris: List<Uri>,
        output: OutputStream,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ) {
        val pages = mutableListOf<PdfPageImage>()
        var totalPages = 0
        uris.forEach { totalPages += getPageCount(context, it) }
        var done = 0

        for (uri in uris) {
            openPdfDescriptor(context, uri).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    for (i in 0 until renderer.pageCount) {
                        val bmp = renderPage(renderer, i, 2.0f)
                        val jpeg = ImageProcessor.toJpegBytes(bmp, 84)
                        pages.add(PdfPageImage(jpeg, bmp.width, bmp.height, PaperMode.FIT_IMAGE))
                        bmp.recycle()
                        done++
                        onProgress(done, totalPages)
                    }
                }
            }
        }
        PdfWriter.write(pages, output)
    }

    fun splitPdf(
        context: Context,
        uri: Uri,
        pageIndicesZeroBased: List<Int>,
        output: OutputStream,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ) {
        val pages = mutableListOf<PdfPageImage>()
        openPdfDescriptor(context, uri).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                val valid = pageIndicesZeroBased.filter { it in 0 until renderer.pageCount }.distinct()
                require(valid.isNotEmpty()) { "Khoảng trang không hợp lệ" }
                valid.forEachIndexed { idx, pageIndex ->
                    val bmp = renderPage(renderer, pageIndex, 2.0f)
                    val jpeg = ImageProcessor.toJpegBytes(bmp, 86)
                    pages.add(PdfPageImage(jpeg, bmp.width, bmp.height, PaperMode.FIT_IMAGE))
                    bmp.recycle()
                    onProgress(idx + 1, valid.size)
                }
            }
        }
        PdfWriter.write(pages, output)
    }

    fun pdfToImages(
        context: Context,
        uri: Uri,
        asPng: Boolean = false,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): Int {
        var savedCount = 0
        val stamp = System.currentTimeMillis()
        openPdfDescriptor(context, uri).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                val total = renderer.pageCount
                for (i in 0 until total) {
                    val bmp = renderPage(renderer, i, 2.2f)
                    val ext = if (asPng) "png" else "jpg"
                    val mime = if (asPng) "image/png" else "image/jpeg"
                    val name = "QuickPDF_${stamp}_p${i + 1}.$ext"

                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, name)
                        put(MediaStore.Images.Media.MIME_TYPE, mime)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/QuickPDF")
                            put(MediaStore.Images.Media.IS_PENDING, 1)
                        }
                    }

                    val imgUri = context.contentResolver.insert(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        values
                    )
                    if (imgUri != null) {
                        context.contentResolver.openOutputStream(imgUri)?.use { os ->
                            bmp.compress(
                                if (asPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,
                                90,
                                os
                            )
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            values.clear()
                            values.put(MediaStore.Images.Media.IS_PENDING, 0)
                            context.contentResolver.update(imgUri, values, null, null)
                        }
                        savedCount++
                    }
                    bmp.recycle()
                    onProgress(i + 1, total)
                }
            }
        }
        return savedCount
    }

    /**
     * Compress PDF to fit under targetMb (e.g., 1.8 MB or 4.8 MB).
     */
    fun compressPdf(
        context: Context,
        uri: Uri,
        targetMb: Float,
        output: OutputStream,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ) {
        openPdfDescriptor(context, uri).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                val count = renderer.pageCount.coerceAtLeast(1)
                val targetBytesPerPage = ((targetMb * 1024f * 1024f) * 0.90f / count).toInt()
                    .coerceIn(28_000, 550_000)

                val scale = when {
                    targetBytesPerPage < 70_000 -> 1.15f
                    targetBytesPerPage < 160_000 -> 1.45f
                    else -> 1.8f
                }

                val pages = mutableListOf<PdfPageImage>()
                for (i in 0 until count) {
                    val bmp = renderPage(renderer, i, scale)
                    var q = 78
                    var jpeg = ImageProcessor.toJpegBytes(bmp, q)
                    while (jpeg.size > targetBytesPerPage && q > 32) {
                        q -= 10
                        jpeg = ImageProcessor.toJpegBytes(bmp, q)
                    }
                    pages.add(PdfPageImage(jpeg, bmp.width, bmp.height, PaperMode.FIT_IMAGE))
                    bmp.recycle()
                    onProgress(i + 1, count)
                }
                PdfWriter.write(pages, output)
            }
        }
    }

    fun signAndWatermarkPdf(
        context: Context,
        uri: Uri,
        watermarkText: String?,
        signatureBitmap: Bitmap?,
        signLastPageOnly: Boolean,
        output: OutputStream,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ) {
        openPdfDescriptor(context, uri).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                val total = renderer.pageCount
                val pages = mutableListOf<PdfPageImage>()
                for (i in 0 until total) {
                    val bmp = renderPage(renderer, i, 2.0f)
                    val applySig = if (signLastPageOnly) (i == total - 1) else true
                    val stamped = ImageProcessor.stampWatermarkAndSignature(
                        bmp,
                        watermarkText,
                        if (applySig) signatureBitmap else null
                    )
                    bmp.recycle()
                    val jpeg = ImageProcessor.toJpegBytes(stamped, 85)
                    pages.add(PdfPageImage(jpeg, stamped.width, stamped.height, PaperMode.FIT_IMAGE))
                    stamped.recycle()
                    onProgress(i + 1, total)
                }
                PdfWriter.write(pages, output)
            }
        }
    }

    fun encryptPdf(
        context: Context,
        uri: Uri,
        userPassword: String,
        output: OutputStream,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ) {
        require(userPassword.isNotBlank()) { "Mật khẩu không được để trống" }
        openPdfDescriptor(context, uri).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                val total = renderer.pageCount
                val pages = mutableListOf<PdfPageImage>()
                for (i in 0 until total) {
                    val bmp = renderPage(renderer, i, 2.0f)
                    val jpeg = ImageProcessor.toJpegBytes(bmp, 85)
                    pages.add(PdfPageImage(jpeg, bmp.width, bmp.height, PaperMode.FIT_IMAGE))
                    bmp.recycle()
                    onProgress(i + 1, total)
                }
                val crypto = PdfCrypto(userPassword, userPassword)
                PdfWriter.write(pages, output, crypto)
            }
        }
    }

    /**
     * Parses ranges like "1-3, 5, 7-9" into 0-based page indices.
     */
    fun parsePageRange(spec: String, maxPages: Int): List<Int> {
        val result = mutableListOf<Int>()
        spec.split(",", ";", " ").map { it.trim() }.filter { it.isNotEmpty() }.forEach { token ->
            if (token.contains("-")) {
                val parts = token.split("-")
                val start = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: return@forEach
                val end = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: return@forEach
                val lo = minOf(start, end).coerceIn(1, maxPages)
                val hi = maxOf(start, end).coerceIn(1, maxPages)
                for (p in lo..hi) result.add(p - 1)
            } else {
                val p = token.toIntOrNull() ?: return@forEach
                if (p in 1..maxPages) result.add(p - 1)
            }
        }
        return result.distinct()
    }
}
