package com.tuananh.quickpdf.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

enum class ScanFilter(val label: String) {
    ORIGINAL("Gốc"),
    ENHANCED("Scan sắc nét"),
    GRAYSCALE("Xám văn bản"),
    BLACK_WHITE("Trắng đen")
}

enum class QualityMode(val label: String, val maxDim: Int, val jpegQuality: Int) {
    HIGH("Gốc (HD)", 2400, 90),
    BALANCED("Cân bằng", 1650, 78),
    COMPACT("Siêu nhẹ", 1200, 62)
}

object ImageProcessor {

    fun decodeWithExif(context: Context, uri: Uri, maxDim: Int = 2048): Bitmap? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, boundsOpts)
        }
        val srcW = boundsOpts.outWidth
        val srcH = boundsOpts.outHeight
        if (srcW <= 0 || srcH <= 0) return null

        var sample = 1
        while (max(srcW / sample, srcH / sample) > maxDim * 2) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: return null

        val orientation = try {
            context.contentResolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        }

        val rotated = if (!matrix.isIdentity) {
            val res = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
            if (res !== raw) raw.recycle()
            res
        } else raw

        return scaleDown(rotated, maxDim)
    }

    fun scaleDown(src: Bitmap, maxDim: Int): Bitmap {
        val longest = max(src.width, src.height)
        if (longest <= maxDim) return src
        val ratio = maxDim.toFloat() / longest.toFloat()
        val w = (src.width * ratio).roundToInt().coerceAtLeast(1)
        val h = (src.height * ratio).roundToInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(src, w, h, true)
        if (scaled !== src) src.recycle()
        return scaled
    }

    fun rotate(src: Bitmap, degrees: Float): Bitmap {
        if (degrees % 360f == 0f) return src
        val m = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    /**
     * Real 4-corner perspective warp using Android Matrix.setPolyToPoly.
     * Corners are normalized [0f..1f] in order: TL, TR, BR, BL.
     */
    fun perspectiveCrop(src: Bitmap, cornersNorm: FloatArray): Bitmap {
        if (cornersNorm.size != 8) return src
        val w = src.width.toFloat()
        val h = src.height.toFloat()

        val x0 = cornersNorm[0] * w; val y0 = cornersNorm[1] * h
        val x1 = cornersNorm[2] * w; val y1 = cornersNorm[3] * h
        val x2 = cornersNorm[4] * w; val y2 = cornersNorm[5] * h
        val x3 = cornersNorm[6] * w; val y3 = cornersNorm[7] * h

        val topW = hypot((x1 - x0).toDouble(), (y1 - y0).toDouble()).toFloat()
        val botW = hypot((x2 - x3).toDouble(), (y2 - y3).toDouble()).toFloat()
        val leftH = hypot((x3 - x0).toDouble(), (y3 - y0).toDouble()).toFloat()
        val rightH = hypot((x2 - x1).toDouble(), (y2 - y1).toDouble()).toFloat()

        val dstW = max(topW, botW).roundToInt().coerceIn(64, 2600)
        val dstH = max(leftH, rightH).roundToInt().coerceIn(64, 2600)

        val srcPts = floatArrayOf(x0, y0, x1, y1, x2, y2, x3, y3)
        val dstPts = floatArrayOf(0f, 0f, dstW.toFloat(), 0f, dstW.toFloat(), dstH.toFloat(), 0f, dstH.toFloat())

        val matrix = Matrix()
        matrix.setPolyToPoly(srcPts, 0, dstPts, 0, 4)

        val out = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(src, matrix, paint)
        return out
    }

    fun applyScanFilter(src: Bitmap, filter: ScanFilter): Bitmap {
        if (filter == ScanFilter.ORIGINAL) return src
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val cm = ColorMatrix()

        when (filter) {
            ScanFilter.ENHANCED -> {
                // Boost contrast & brighten paper background
                val contrast = 1.38f
                val translate = (-0.5f * contrast + 0.5f) * 255f + 16f
                cm.set(floatArrayOf(
                    contrast, 0f, 0f, 0f, translate,
                    0f, contrast, 0f, 0f, translate,
                    0f, 0f, contrast, 0f, translate,
                    0f, 0f, 0f, 1f, 0f
                ))
            }
            ScanFilter.GRAYSCALE -> {
                cm.setSaturation(0f)
                val contrast = 1.25f
                val translate = (-0.5f * contrast + 0.5f) * 255f + 12f
                cm.postConcat(ColorMatrix(floatArrayOf(
                    contrast, 0f, 0f, 0f, translate,
                    0f, contrast, 0f, 0f, translate,
                    0f, 0f, contrast, 0f, translate,
                    0f, 0f, 0f, 1f, 0f
                )))
            }
            ScanFilter.BLACK_WHITE -> {
                cm.setSaturation(0f)
                val contrast = 2.6f
                val translate = (-0.5f * contrast + 0.5f) * 255f + 35f
                cm.postConcat(ColorMatrix(floatArrayOf(
                    contrast, 0f, 0f, 0f, translate,
                    0f, contrast, 0f, 0f, translate,
                    0f, 0f, contrast, 0f, translate,
                    0f, 0f, 0f, 1f, 0f
                )))
            }
            ScanFilter.ORIGINAL -> {}
        }

        paint.colorFilter = ColorMatrixColorFilter(cm)
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    fun stampWatermarkAndSignature(
        src: Bitmap,
        watermarkText: String?,
        signatureBitmap: Bitmap?
    ): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)

        if (!watermarkText.isNullOrBlank()) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(65, 220, 38, 38)
                textSize = (out.width * 0.068f).coerceIn(28f, 120f)
                isFakeBoldText = true
                textAlign = Paint.Align.CENTER
            }
            canvas.save()
            canvas.rotate(-32f, out.width / 2f, out.height / 2f)
            val stepY = paint.textSize * 3.8f
            var y = -out.height * 0.2f
            while (y < out.height * 1.3f) {
                canvas.drawText(watermarkText, out.width / 2f, y, paint)
                y += stepY
            }
            canvas.restore()
        }

        if (signatureBitmap != null) {
            val sigTargetW = (out.width * 0.30f).roundToInt().coerceAtLeast(120)
            val sigTargetH = (sigTargetW * (signatureBitmap.height.toFloat() / signatureBitmap.width.coerceAtLeast(1))).roundToInt()
            val scaledSig = Bitmap.createScaledBitmap(signatureBitmap, sigTargetW, sigTargetH.coerceAtLeast(40), true)
            val left = out.width - scaledSig.width - (out.width * 0.06f)
            val top = out.height - scaledSig.height - (out.height * 0.05f)
            canvas.drawBitmap(scaledSig, left, top, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            if (scaledSig !== signatureBitmap) scaledSig.recycle()
        }

        return out
    }

    fun toJpegBytes(bitmap: Bitmap, quality: Int): ByteArray {
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(25, 98), baos)
        return baos.toByteArray()
    }
}
