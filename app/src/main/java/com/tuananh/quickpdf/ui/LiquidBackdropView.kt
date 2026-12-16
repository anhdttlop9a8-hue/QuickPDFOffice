package com.tuananh.quickpdf.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Refined Apple iOS 26 Keynote "Liquid Daylight" atmospheric wallpaper.
 * Renders crisp luminous sky-sapphire & sea-glass ribbons so transparent Liquid Glass cards
 * visibly bend, refract, and frost the flowing color bands beneath them.
 * Also publishes its own fast 0.25x BitmapShader for card-level optical refraction.
 */
class LiquidBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var phase = 0f
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ribbonPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ribbonPath = Path()
    private var animator: ValueAnimator? = null

    private var snapshotBmp: Bitmap? = null
    private var snapshotCanvas: Canvas? = null
    private var snapshotShader: BitmapShader? = null
    private val snapScale = 0.25f

    fun getWallpaperShader(): BitmapShader? = snapshotShader

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
            duration = 22000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
                (parent as? LiveBackdropFrameLayout)?.notifyBackdropChanged()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        snapshotBmp?.recycle()
        snapshotBmp = null
        snapshotCanvas = null
        snapshotShader = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)

        // Render into compact offscreen buffer first, then draw smoothly onto screen
        val bw = (w * snapScale).toInt().coerceAtLeast(16)
        val bh = (h * snapScale).toInt().coerceAtLeast(16)
        if (snapshotBmp == null || snapshotBmp!!.width != bw || snapshotBmp!!.height != bh) {
            snapshotBmp?.recycle()
            snapshotBmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            snapshotCanvas = Canvas(snapshotBmp!!)
            snapshotShader = BitmapShader(snapshotBmp!!, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                val m = Matrix()
                m.setScale(1f / snapScale, 1f / snapScale)
                setLocalMatrix(m)
            }
        }

        val sc = snapshotCanvas
        if (sc != null) {
            val save = sc.save()
            sc.scale(snapScale, snapScale)
            drawWallpaperScene(sc, w, h)
            sc.restoreToCount(save)
            canvas.drawBitmap(snapshotBmp!!, null, android.graphics.RectF(0f, 0f, w, h), bgPaint)
        } else {
            drawWallpaperScene(canvas, w, h)
        }
    }

    private fun drawWallpaperScene(canvas: Canvas, w: Float, h: Float) {
        // Luminous iOS 26 daylight sky-to-pearl gradient
        bgPaint.shader = LinearGradient(
            0f, 0f, w * 0.6f, h,
            intArrayOf(
                Color.parseColor("#C7DDFC"),
                Color.parseColor("#E3EEFD"),
                Color.parseColor("#D6E7FB"),
                Color.parseColor("#C5DCF8")
            ),
            floatArrayOf(0f, 0.35f, 0.70f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // Flowing translucent Apple-style Liquid Ocean / Sky glass wave 1
        ribbonPath.reset()
        val y1 = h * (0.20f + 0.04f * sin(phase))
        ribbonPath.moveTo(-w * 0.1f, y1)
        ribbonPath.cubicTo(
            w * 0.30f, y1 - h * 0.14f,
            w * 0.68f, y1 + h * 0.16f,
            w * 1.15f, y1 - h * 0.05f
        )
        ribbonPath.lineTo(w * 1.15f, y1 + h * 0.28f)
        ribbonPath.cubicTo(
            w * 0.65f, y1 + h * 0.42f,
            w * 0.25f, y1 + h * 0.14f,
            -w * 0.1f, y1 + h * 0.24f
        )
        ribbonPath.close()
        ribbonPaint.shader = LinearGradient(
            0f, y1 - h * 0.1f, w, y1 + h * 0.35f,
            intArrayOf(
                Color.argb(190, 56, 152, 255),
                Color.argb(165, 96, 185, 255),
                Color.argb(140, 129, 140, 248)
            ),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(ribbonPath, ribbonPaint)

        // Flowing daylight aqua-pearl wave 2 (creates crisp refractive contrast behind cards)
        ribbonPath.reset()
        val y2 = h * (0.64f + 0.04f * cos(phase * 0.9f))
        ribbonPath.moveTo(-w * 0.1f, y2)
        ribbonPath.cubicTo(
            w * 0.35f, y2 + h * 0.15f,
            w * 0.72f, y2 - h * 0.14f,
            w * 1.15f, y2 + h * 0.06f
        )
        ribbonPath.lineTo(w * 1.15f, y2 + h * 0.34f)
        ribbonPath.lineTo(-w * 0.1f, y2 + h * 0.34f)
        ribbonPath.close()
        ribbonPaint.shader = LinearGradient(
            0f, y2 - h * 0.1f, w, y2 + h * 0.32f,
            intArrayOf(
                Color.argb(170, 52, 199, 175),
                Color.argb(165, 59, 130, 246),
                Color.argb(150, 99, 102, 241)
            ),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(ribbonPath, ribbonPaint)

        // Soft bright sunlight highlight orb
        drawOrb(
            canvas,
            cx = w * (0.78f + 0.10f * cos(phase)),
            cy = h * (0.14f + 0.05f * sin(phase)),
            radius = w * 0.65f,
            color = Color.argb(180, 255, 255, 255)
        )
        drawOrb(
            canvas,
            cx = w * (0.18f + 0.10f * sin(phase * 0.8f)),
            cy = h * (0.50f + 0.05f * cos(phase)),
            radius = w * 0.58f,
            color = Color.argb(135, 255, 248, 240)
        )
    }

    private fun drawOrb(canvas: Canvas, cx: Float, cy: Float, radius: Float, color: Int) {
        orbPaint.shader = RadialGradient(
            cx, cy, radius.coerceAtLeast(1f),
            intArrayOf(color, Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius, orbPaint)
    }
}
