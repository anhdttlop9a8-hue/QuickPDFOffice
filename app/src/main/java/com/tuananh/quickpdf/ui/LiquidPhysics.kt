package com.tuananh.quickpdf.ui

import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.Choreographer
import android.view.View
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Exact Damped Harmonic Oscillator (Hooke's Law + Viscous Damping):
 *   a = -k * (x - target) - c * v,   where c = 2 * zeta * sqrt(k)
 * Synchronized to display refresh rate (60Hz / 90Hz / 120Hz) via Choreographer.
 */
class Spring1D(
    initialValue: Float = 0f,
    var stiffness: Float = 360f,
    var dampingRatio: Float = 0.72f
) {
    var value: Float = initialValue
    var velocity: Float = 0f
    var target: Float = initialValue

    private var running = false
    private var lastFrameNanos = 0L
    private var onUpdate: ((value: Float, velocity: Float) -> Unit)? = null

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            val dt = if (lastFrameNanos == 0L) {
                1f / 60f
            } else {
                ((frameTimeNanos - lastFrameNanos) / 1_000_000_000.0f).coerceIn(0.001f, 0.032f)
            }
            lastFrameNanos = frameTimeNanos

            // 2-step semi-implicit Euler for unconditional high-stiffness stability
            val steps = 2
            val subDt = dt / steps
            val c = 2f * dampingRatio * sqrt(stiffness)
            for (s in 0 until steps) {
                val displacement = value - target
                val accel = -stiffness * displacement - c * velocity
                velocity += accel * subDt
                value += velocity * subDt
            }

            onUpdate?.invoke(value, velocity)

            if (abs(value - target) < 0.0008f && abs(velocity) < 0.004f) {
                value = target
                velocity = 0f
                running = false
                onUpdate?.invoke(value, 0f)
            } else {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }

    fun animateTo(
        newTarget: Float,
        initialVelocity: Float? = null,
        listener: (value: Float, velocity: Float) -> Unit
    ) {
        target = newTarget
        if (initialVelocity != null) velocity = initialVelocity
        onUpdate = listener
        if (!running) {
            running = true
            lastFrameNanos = 0L
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    fun snapTo(v: Float) {
        running = false
        value = v
        target = v
        velocity = 0f
    }

    fun stop() {
        running = false
    }
}

/**
 * Hardware Gaussian Backdrop Blur Animator (API 31+ RenderEffect) driven by Spring1D physics.
 */
object BlurAnimator {

    private val blurSprings = mutableMapOf<Int, Spring1D>()

    fun animateBlur(view: View, targetRadiusPx: Float, stiffness: Float = 260f, damping: Float = 0.85f) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val key = System.identityHashCode(view)
        val spring = blurSprings.getOrPut(key) { Spring1D(0f, stiffness, damping) }
        spring.stiffness = stiffness
        spring.dampingRatio = damping
        spring.animateTo(targetRadiusPx) { radius, _ ->
            if (radius <= 0.35f) {
                view.setRenderEffect(null)
            } else {
                view.setRenderEffect(
                    RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)
                )
            }
        }
    }
}
