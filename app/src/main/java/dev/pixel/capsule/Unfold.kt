package dev.pixel.capsule

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View

/** Width, height and compact half-width of a capsule, each on its own spring. */
class Unfold(private val view: View, rest: Float, private val resize: () -> Unit) {
    private val width = Spring(0f)
    private val height = Spring(0f)
    val rest = Spring(rest)
    private val springs = listOf(width, height, this.rest)
    val x get() = width.value.coerceIn(0f, 1f)
    val y get() = height.value.coerceAtLeast(0f)
    var animator: ValueAnimator? = null
        private set
    var open = false
        private set
    val animating get() = animator != null
    val large get() = open || animating && (x > 0f || y > 0f)
    // Buttons answer as soon as they stand still, before the spring fully settles.
    val ready get() = open && y > .95f

    fun expand(show: Boolean) {
        if (show == open) return
        open = show
        PanelMotion.aim(width, height, show)
        run()
    }

    fun rest(to: Float) {
        if (rest.target == to) return
        rest.aim(to, 420f, .72f)
        run()
    }

    private fun cancel() {
        val previous = animator
        animator = null // cancel() also dispatches onAnimationEnd synchronously.
        previous?.cancel()
    }

    fun clear() {
        cancel()
        open = false
        width.snap(0f)
        height.snap(0f)
        rest.snap(rest.target)
    }

    private fun settle() {
        springs.forEach { it.snap(it.target) }
        resize()
        view.invalidate()
    }

    private fun run() {
        cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) return settle()
        springs.forEach { it.restart() }
        val motion = ValueAnimator.ofFloat(0f, PanelMotion.SETTLE_MS / 1000f).apply {
            duration = PanelMotion.SETTLE_MS
            interpolator = null
            addUpdateListener { time ->
                springs.forEach { it.at(time.animatedValue as Float) }
                view.invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator !== animation) return
                    animator = null
                    settle()
                }
            })
        }
        animator = motion
        resize()
        motion.start()
    }
}
