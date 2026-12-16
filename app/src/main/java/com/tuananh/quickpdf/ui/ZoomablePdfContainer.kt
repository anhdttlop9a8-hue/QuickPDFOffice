package com.tuananh.quickpdf.ui

import android.content.Context
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.FrameLayout

/**
 * Smooth Pinch-to-Zoom + Double-Tap Zoom + Single-Tap Chrome Toggle container for PDF reading.
 */
class ZoomablePdfContainer @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    var onSingleTap: (() -> Unit)? = null

    private var currentScale = 1f
    private var translateX = 0f
    private var lastTouchX = 0f
    private var isPanning = false

    private val zoomSpring = Spring1D(1f, stiffness = 360f, dampingRatio = 0.78f)

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val target = (currentScale * detector.scaleFactor).coerceIn(1f, 3.5f)
                applyZoom(target)
                return true
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val target = if (currentScale > 1.3f) 1f else 2.2f
                zoomSpring.snapTo(currentScale)
                zoomSpring.animateTo(target) { s, _ -> applyZoom(s) }
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                onSingleTap?.invoke()
                return true
            }
        }
    )

    private fun applyZoom(scale: Float) {
        currentScale = scale
        val child = getChildAt(0) ?: return
        child.scaleX = currentScale
        child.scaleY = currentScale
        val maxPanX = ((width * (currentScale - 1f)) / 2f).coerceAtLeast(0f)
        translateX = translateX.coerceIn(-maxPanX, maxPanX)
        child.translationX = translateX
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(ev)
        gestureDetector.onTouchEvent(ev)

        if (currentScale > 1.02f && !scaleDetector.isInProgress) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastTouchX = ev.x
                    isPanning = true
                }
                MotionEvent.ACTION_MOVE -> if (isPanning) {
                    val dx = ev.x - lastTouchX
                    lastTouchX = ev.x
                    val maxPanX = ((width * (currentScale - 1f)) / 2f).coerceAtLeast(0f)
                    translateX = (translateX + dx).coerceIn(-maxPanX, maxPanX)
                    getChildAt(0)?.translationX = translateX
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> isPanning = false
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onDetachedFromWindow() {
        zoomSpring.stop()
        super.onDetachedFromWindow()
    }
}
