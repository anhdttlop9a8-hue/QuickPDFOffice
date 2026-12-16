package com.tuananh.quickpdf.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/**
 * Interactive 4-corner perspective crop overlay for Document Scanning.
 */
class PerspectiveCropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var bitmap: Bitmap? = null
    private val imgRect = RectF()
    // Normalized [0..1] corners: TL, TR, BR, BL
    private val corners = floatArrayOf(0.08f, 0.08f, 0.92f, 0.08f, 0.92f, 0.92f, 0.08f, 0.92f)
    private var activeCorner = -1

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }
    private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 56, 189, 248)
        style = Paint.Style.FILL
    }
    private val handleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val quadFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(45, 56, 189, 248)
        style = Paint.Style.FILL
    }

    fun setImage(bmp: Bitmap, initialCorners: FloatArray? = null) {
        bitmap = bmp
        if (initialCorners != null && initialCorners.size == 8) {
            System.arraycopy(initialCorners, 0, corners, 0, 8)
        }
        computeImgRect()
        invalidate()
    }

    fun getNormalizedCorners(): FloatArray = corners.copyOf()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        computeImgRect()
    }

    private fun computeImgRect() {
        val bmp = bitmap ?: return
        if (width <= 0 || height <= 0) return
        val pad = 32f
        val availW = (width - pad * 2).coerceAtLeast(1f)
        val availH = (height - pad * 2).coerceAtLeast(1f)
        val scale = minOf(availW / bmp.width, availH / bmp.height)
        val dw = bmp.width * scale
        val dh = bmp.height * scale
        val left = (width - dw) / 2f
        val top = (height - dh) / 2f
        imgRect.set(left, top, left + dw, top + dh)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = bitmap ?: return
        canvas.drawBitmap(bmp, null, imgRect, null)

        val pts = FloatArray(8) { i ->
            if (i % 2 == 0) imgRect.left + corners[i] * imgRect.width()
            else imgRect.top + corners[i] * imgRect.height()
        }

        val path = Path().apply {
            moveTo(pts[0], pts[1])
            lineTo(pts[2], pts[3])
            lineTo(pts[4], pts[5])
            lineTo(pts[6], pts[7])
            close()
        }
        canvas.drawPath(path, quadFill)
        canvas.drawPath(path, linePaint)

        for (i in 0 until 4) {
            val cx = pts[i * 2]
            val cy = pts[i * 2 + 1]
            canvas.drawCircle(cx, cy, 24f, handleFill)
            canvas.drawCircle(cx, cy, 24f, handleStroke)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (imgRect.isEmpty) return false
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                var best = -1
                var bestDist = 90f
                for (i in 0 until 4) {
                    val cx = imgRect.left + corners[i * 2] * imgRect.width()
                    val cy = imgRect.top + corners[i * 2 + 1] * imgRect.height()
                    val d = hypot((event.x - cx).toDouble(), (event.y - cy).toDouble()).toFloat()
                    if (d < bestDist) {
                        bestDist = d
                        best = i
                    }
                }
                activeCorner = best
                return best >= 0
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeCorner >= 0) {
                    val nx = ((event.x - imgRect.left) / imgRect.width()).coerceIn(0f, 1f)
                    val ny = ((event.y - imgRect.top) / imgRect.height()).coerceIn(0f, 1f)
                    corners[activeCorner * 2] = nx
                    corners[activeCorner * 2 + 1] = ny
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activeCorner = -1
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return super.onTouchEvent(event)
    }
}
