package com.bluegrain.garageaid.ui.tablet

import com.bluegrain.garageaid.*

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator

/** A non-intercepting, two-pulse focus outline. Re-resolves bounds while the screen moves. */
internal class UiSpotlight(private val view: View, private val resolve: () -> RectF?,
    private val color: Int, private val surface: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var progress = 0f
    private var animator: ValueAnimator? = null
    private val handler = Handler(Looper.getMainLooper())
    private val remove = Runnable { close() }
    fun show(label: String) {
        setBounds(0, 0, view.width, view.height)
        view.overlay.add(this)
        view.announceForAccessibility("Assistant pointing to $label")
        if (!ValueAnimator.areAnimatorsEnabled()) { handler.postDelayed(remove, 2200); return }
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1100; repeatCount = 1; interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { progress = it.animatedValue as Float; invalidateSelf() }
            addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(animation: Animator) { close() } })
            start()
        }
    }
    fun close() { handler.removeCallbacks(remove); animator?.removeAllListeners(); animator?.cancel(); animator = null; view.overlay.remove(this) }
    override fun draw(canvas: Canvas) {
        val rect = resolve() ?: return
        val density = view.resources.displayMetrics.density
        rect.inset(-(3 + progress * 5) * density, -(3 + progress * 5) * density)
        paint.alpha = 255; paint.color = surface; paint.strokeWidth = 6 * density
        canvas.drawRoundRect(rect, 10 * density, 10 * density, paint)
        paint.color = color; paint.alpha = (255 - progress * 90).toInt(); paint.strokeWidth = 3 * density
        canvas.drawRoundRect(rect, 10 * density, 10 * density, paint)
    }
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
