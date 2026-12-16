package com.tuananh.quickpdf.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/**
 * 100% Offline On-Device OCR via Google ML Kit Text Recognition.
 */
object OcrEngine {

    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    fun recognizeBitmap(
        bitmap: Bitmap,
        onSuccess: (String) -> Unit,
        onError: (Exception) -> Unit
    ) {
        val image = InputImage.fromBitmap(bitmap, 0)
        recognizer.process(image)
            .addOnSuccessListener { visionText ->
                onSuccess(visionText.text.ifBlank { "(Không nhận diện được chữ nào trong ảnh)" })
            }
            .addOnFailureListener { e -> onError(e) }
    }

    fun recognizeImageUri(
        context: Context,
        uri: Uri,
        onSuccess: (String) -> Unit,
        onError: (Exception) -> Unit
    ) {
        try {
            val bmp = ImageProcessor.decodeWithExif(context, uri, 2000)
                ?: throw IllegalStateException("Không đọc được ảnh")
            recognizeBitmap(bmp, { txt ->
                bmp.recycle()
                onSuccess(txt)
            }, { err ->
                bmp.recycle()
                onError(err)
            })
        } catch (e: Exception) {
            onError(e)
        }
    }

    fun recognizePdfFirstPages(
        context: Context,
        pdfUri: Uri,
        maxPages: Int = 5,
        onSuccess: (String) -> Unit,
        onError: (Exception) -> Unit
    ) {
        try {
            val pfd = PdfToolkit.openPdfDescriptor(context, pdfUri)
            val renderer = PdfRenderer(pfd)
            val count = minOf(renderer.pageCount, maxPages)
            if (count <= 0) {
                renderer.close()
                pfd.close()
                onSuccess("(PDF không có trang nào)")
                return
            }

            val sb = StringBuilder()
            fun next(idx: Int) {
                if (idx >= count) {
                    renderer.close()
                    pfd.close()
                    onSuccess(sb.toString().trim().ifBlank { "(Không tìm thấy văn bản)" })
                    return
                }
                val bmp = PdfToolkit.renderPage(renderer, idx, 2.0f)
                recognizeBitmap(bmp, { text ->
                    bmp.recycle()
                    sb.append("--- Trang ${idx + 1} ---\n").append(text).append("\n\n")
                    next(idx + 1)
                }, { err ->
                    bmp.recycle()
                    renderer.close()
                    pfd.close()
                    onError(err)
                })
            }
            next(0)
        } catch (e: Exception) {
            onError(e)
        }
    }
}
