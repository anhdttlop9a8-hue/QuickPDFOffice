package com.tuananh.quickpdf.ui

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

/**
 * iOS 26 Liquid Glass spring micro-interaction & staggered entrance animations.
 */
object SpringTouch {

    @SuppressLint("ClickableViewAccessibility")
    fun attach(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate()
                        .scaleX(0.955f)
                        .scaleY(0.955f)
                        .alpha(0.92f)
                        .setDuration(105L)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .setDuration(260L)
                        .setInterpolator(OvershootInterpolator(1.7f))
                        .start()
                }
            }
            false
        }
    }

    fun animatePageEnter(view: View) {
        view.alpha = 0f
        view.scaleX = 0.975f
        view.scaleY = 0.975f
        view.translationY = 18f
        view.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(260L)
            .setInterpolator(DecelerateInterpolator(2.0f))
            .start()
    }

    fun animateStaggeredChildren(container: ViewGroup) {
        var idx = 0
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            child.alpha = 0f
            child.translationY = 24f
            child.scaleX = 0.96f
            child.scaleY = 0.96f
            child.animate()
                .alpha(1f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setStartDelay((idx * 36L).coerceAtMost(240L))
                .setDuration(280L)
                .setInterpolator(DecelerateInterpolator(1.8f))
                .start()
            idx++
        }
    }
}
