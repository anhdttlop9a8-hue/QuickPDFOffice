package com.tuananh.quickpdf.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout

/**
 * Provides a live downscaled BitmapShader of the scene behind Liquid Glass surfaces
 * so AGSL RuntimeShaders can perform genuine Snell's Law optical refraction & frosted blur.
 */
interface BackdropShaderProvider {
    fun getBackdropShader(): BitmapShader?
    fun getBackdropScale(): Float
}

/**
 * Container that captures its designated backdrop children (wallpaper + scrolling content)
 * into a reusable 0.30x offscreen Bitmap each frame so floating Liquid Glass overlays
 * (like LiquidTabBar and floating Reader toolbars) refract live scrolling content at 60fps.
 */
class LiveBackdropFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs), BackdropShaderProvider {

    private val captureScale = 0.30f
    private var buffer: Bitmap? = null
    private var bufferCanvas: Canvas? = null
    private var shader: BitmapShader? = null
    private var isCapturing = false

    /** IDs of overlay views that should NOT be captured into the backdrop buffer (e.g., floating bars). */
    var excludedOverlayIds: Set<Int> = emptySet()

    private val scrollListener = android.view.ViewTreeObserver.OnScrollChangedListener {
        notifyBackdropChanged()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnScrollChangedListener(scrollListener)
    }

    fun notifyBackdropChanged() {
        invalidate()
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.id in excludedOverlayIds && child.visibility == View.VISIBLE) {
                child.invalidate()
            }
        }
    }

    override fun getBackdropShader(): BitmapShader? = shader
    override fun getBackdropScale(): Float = captureScale

    override fun dispatchDraw(canvas: Canvas) {
        if (!isCapturing && width > 0 && height > 0) {
            captureBackdrop()
        }
        super.dispatchDraw(canvas)
    }

    private fun captureBackdrop() {
        val bw = (width * captureScale).toInt().coerceAtLeast(16)
        val bh = (height * captureScale).toInt().coerceAtLeast(16)
        if (buffer == null || buffer!!.width != bw || buffer!!.height != bh) {
            buffer?.recycle()
            buffer = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            bufferCanvas = Canvas(buffer!!)
            shader = BitmapShader(buffer!!, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                val m = Matrix()
                m.setScale(1f / captureScale, 1f / captureScale)
                setLocalMatrix(m)
            }
        }
        val bc = bufferCanvas ?: return
        isCapturing = true
        try {
            val save = bc.save()
            bc.scale(captureScale, captureScale)
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == View.VISIBLE && child.id !in excludedOverlayIds) {
                    val cs = bc.save()
                    bc.translate(child.left + child.translationX, child.top + child.translationY)
                    child.draw(bc)
                    bc.restoreToCount(cs)
                }
            }
            bc.restoreToCount(save)
        } finally {
            isCapturing = false
        }
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnScrollChangedListener(scrollListener)
        buffer?.recycle()
        buffer = null
        bufferCanvas = null
        shader = null
        super.onDetachedFromWindow()
    }
}
