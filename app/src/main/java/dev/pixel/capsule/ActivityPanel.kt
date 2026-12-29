package dev.pixel.capsule

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.content.Intent
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class ActivityPanel(
    context: Context,
    val resize: () -> Unit,
    val cycle: (Int) -> Unit,
    val action: (String) -> Unit
) : View(context) {
    private val dp get() = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        fontFeatureSettings = "tnum"
    }
    private val bolt = Path().apply {
        moveTo(2f, -11f)
        lineTo(-7f, 1f)
        lineTo(-1f, 1f)
        lineTo(-2f, 11f)
        lineTo(7f, -1f)
        lineTo(1f, -1f)
        close()
    }
    private val olive = 0xffd6e5a8.toInt()
    private val surface = 0xff282d20.toInt()
    private var current: LiveItem? = null
    private var body: StaticLayout? = null
    private var sender = ""
    private val hold = Runnable {
        if (!tracking) return@Runnable
        tracking = false
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        collapse()
        context.startActivity(Intent(context, QuickActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    private var multiple = false
    // Nothing to show: only the touch zone around the camera remains.
    private val hidden get() = current?.kind == "quick" && !multiple
    private var progress = 0f
    private var animator: ValueAnimator? = null
    private var tracking = false
    private var pressed: String? = null
    private var startX = 0f
    private var startY = 0f
    var topBar = 0
    var open = false
        private set
    val animating get() = animator != null
    val needsLargeWindow get() = PanelMotion.needsLargeWindow(open, progress)

    fun bind(item: LiveItem, count: Int) {
        if (current?.kind != item.kind || current?.finished != item.finished) tracking = false
        if (current != item) body = null
        current = item
        multiple = count > 1
        contentDescription = "${item.title}, ${item.value}"
        invalidate()
    }

    private fun stopMotion() {
        val previous = animator
        animator = null
        previous?.cancel()
    }

    fun clear() {
        stopMotion()
        current = null
        body = null
        contentDescription = null
        tracking = false
        removeCallbacks(hold)
        open = false
        progress = 0f
        invalidate()
    }

    fun collapse() = expand(false)

    private fun expand(show: Boolean) {
        if (current == null || show == open) return
        stopMotion()
        open = show
        if (show) resize()
        val target = if (show) 1f else 0f
        val ms = PanelMotion.durationMs(progress, target)
        if (ms == 0L || !ValueAnimator.areAnimatorsEnabled()) {
            progress = target
            if (!show) resize()
            invalidate()
            return
        }
        val motion = ValueAnimator.ofFloat(progress, target).apply {
            duration = ms
            setInterpolator { PanelMotion.ease(it) }
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator !== animation) return
                    animator = null
                    progress = target
                    if (!show) resize()
                    invalidate()
                }
            })
        }
        animator = motion
        motion.start()
    }

    private val LiveItem.clock get() = kind == "timer" || kind == "watch"
    private val LiveItem.twoButtons get() = if (clock) !finished else action != null

    private fun buttonAt(x: Float, y: Float, item: LiveItem): String? {
        val w = width / dp
        if (!open || animating || (y-topBar)/dp !in 107f..155f || x/dp !in 16f..w-16f) return null
        return when {
            !item.twoButtons -> if (item.clock) "reset" else "dismiss"
            x/dp < w/2 - 4 -> if (item.clock) "toggle" else "act"
            x/dp > w/2 + 4 -> if (item.clock) "reset" else "dismiss"
            else -> null
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        if (current == null) return false
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        expand(!open)
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val item = current ?: return false
        if (event.actionMasked != MotionEvent.ACTION_MOVE) {
            removeCallbacks(hold)
            pressed = if (event.actionMasked == MotionEvent.ACTION_DOWN) buttonAt(event.x, event.y, item) else null
            invalidate()
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_OUTSIDE -> {
                tracking = false
                collapse()
            }
            MotionEvent.ACTION_DOWN -> {
                tracking = true
                startX = event.x
                startY = event.y
                postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE ->
                if (max(abs(event.x-startX), abs(event.y-startY)) > slop) removeCallbacks(hold)
            MotionEvent.ACTION_POINTER_DOWN -> tracking = false
            MotionEvent.ACTION_CANCEL -> {
                // The system claims fast swipes from the top edge before they end.
                val down = tracking && hidden && !open && event.y-startY > max(slop.toFloat(), abs(event.x-startX))
                tracking = false
                if (down) action("claimed")
            }
            MotionEvent.ACTION_UP -> {
                if (!tracking) return true
                tracking = false
                val dx = abs(event.x-startX)
                val dy = abs(event.y-startY)
                when {
                    dx > dy && dx >= 36*dp -> if (!hidden) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        cycle(if (event.x < startX) 1 else -1)
                    }
                    dy >= dx && dy >= 36*dp && hidden && !open -> if (event.y > startY) action("shade")
                    dy >= dx && dy >= 36*dp -> expand(event.y > startY)
                    max(dx,dy) > slop -> return true
                    !open || (startY <= topBar && event.y <= topBar) -> performClick()
                    else -> {
                        val command = buttonAt(startX, startY, item) ?: return true
                        if (buttonAt(event.x, event.y, item) == command) {
                            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            action(command)
                        }
                    }
                }
            }
        }
        return true
    }

    private fun Canvas.symbol(item: LiveItem, x: Float, y: Float, size: Float, opacity: Int = 255) {
        save()
        translate(x,y)
        scale(size,size)
        ink.color = olive
        ink.alpha = opacity
        ink.style = Paint.Style.STROKE
        ink.strokeWidth = 2f
        when (item.kind) {
            "power" -> {
                ink.style = Paint.Style.FILL
                drawPath(bolt,ink)
            }
            "audio" -> {
                drawArc(-9f,-9f,9f,9f,180f,180f,false,ink)
                drawRoundRect(-9f,0f,-5f,8f,2f,2f,ink)
                drawRoundRect(5f,0f,9f,8f,2f,2f,ink)
            }
            "message" -> {
                drawRoundRect(-9f,-8f,9f,5f,4f,4f,ink)
                drawLine(-4f,5f,-6f,10f,ink)
                drawLine(-6f,10f,1f,5f,ink)
            }
            "car" -> {
                drawRoundRect(-9f,-1f,9f,6f,2.5f,2.5f,ink)
                drawLine(-7f,-1f,-4.5f,-7f,ink)
                drawLine(-4.5f,-7f,4.5f,-7f,ink)
                drawLine(4.5f,-7f,7f,-1f,ink)
                drawLine(-6f,6f,-6f,9f,ink)
                drawLine(6f,6f,6f,9f,ink)
            }
            "grid" -> {
                drawLine(-4f,-10f,-4f,-5f,ink)
                drawLine(4f,-10f,4f,-5f,ink)
                drawRoundRect(-7f,-5f,7f,4f,3f,3f,ink)
                drawLine(0f,4f,0f,10f,ink)
            }
            "quick" -> {
                ink.style = Paint.Style.FILL
                for (dx in -1..1 step 2) for (dy in -1..1 step 2) drawCircle(dx*5f,dy*5f,3f,ink)
            }
            else -> {
                drawCircle(0f,1f,8f,ink)
                if (item.kind == "watch") {
                    drawLine(-2f,-10f,2f,-10f,ink)
                    drawLine(7f,-5f,8.5f,-6.5f,ink)
                }
                if (item.finished) {
                    drawLine(-4f,1f,-1f,4f,ink)
                    drawLine(-1f,4f,4f,-2f,ink)
                } else if (!item.running) {
                    drawLine(-2f,-1.5f,-2f,3.5f,ink)
                    drawLine(2f,-1.5f,2f,3.5f,ink)
                } else {
                    drawLine(0f,-4f,0f,1f,ink)
                    drawLine(0f,1f,3f,3f,ink)
                }
            }
        }
        ink.style = Paint.Style.FILL
        restore()
    }

    private fun Canvas.label(text: String, x: Float, baseline: Float, size: Float,
                             limit: Float, color: Int, centered: Boolean = false) {
        ink.typeface = Typeface.DEFAULT_BOLD
        ink.textAlign = if (centered) Paint.Align.CENTER else Paint.Align.LEFT
        ink.textSize = size
        val measured = ink.measureText(text)
        if (measured > limit) ink.textSize = size * limit / measured
        ink.color = color
        drawText(text,x,baseline,ink)
    }

    private fun Canvas.button(left: Float, right: Float, text: String, primary: Boolean) {
        ink.color = if (primary) olive else surface
        drawRoundRect(left,107f,right,155f,24f,24f,ink)
        if (pressed != null && pressed == current?.let { buttonAt((left+right)/2*dp, topBar+131f*dp, it) }) {
            ink.color = if (primary) 0x33000000 else 0x33ffffff
            drawRoundRect(left,107f,right,155f,24f,24f,ink)
        }
        label(text,(left+right)/2,136f,15f,right-left-22,if (primary) Color.BLACK else olive,true)
    }

    private fun Canvas.message(item: LiveItem, w: Float) {
        val text = body ?: run {
            sender = TextUtils.ellipsize(item.title, TextPaint().apply {
                typeface = Typeface.DEFAULT_BOLD; textSize = 16f }, w-48, TextUtils.TruncateAt.END).toString()
            StaticLayout.Builder.obtain(item.value, 0, item.value.length,
            TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 18f; color = Color.WHITE }, (w-48).toInt())
            .setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).build().also { body = it }
        }
        label(sender,24f,34f,16f,w-48,olive)
        save()
        translate(24f,46f)
        text.draw(this)
        restore()
        if (item.action != null) {
            button(16f,w/2-4,item.action,true)
            button(w/2+4,w-16,"Закрити",false)
        } else button(16f,w-16,"Закрити",true)
    }

    private fun Canvas.details(item: LiveItem, w: Float) {
        if (item.kind == "message") return message(item, w)
        val mid = w/2
        val title = if (item.finished) "Час вийшов" else item.title
        label(title,24f,34f,16f,w-126,olive)
        label(item.value,22f,84f,if (item.clock) 48f else 36f,w-124,Color.WHITE)
        ink.color = surface
        drawCircle(w-54,54f,32f,ink)
        symbol(item,w-54,54f,1.55f)
        when {
            item.twoButtons -> {
                button(16f,mid-4,item.action ?: if (item.running) "Пауза" else "Старт",true)
                button(mid+4,w-16,if (item.kind == "quick") "Усі дії" else "Скинути",false)
            }
            item.finished -> button(16f,w-16,"Скинути",true)
            else -> button(16f,w-16,if (item.kind == "quick") "Усі дії" else "Закрити",true)
        }
    }

    override fun onDraw(canvas: Canvas) = with(canvas) {
        val item = current ?: return@with
        if (hidden && progress == 0f) return@with
        scale(dp,dp)
        val w = width / dp
        val h = topBar / dp
        val mid = w/2
        val cy = h/2
        val rest = if (hidden) 20f else 72f
        val half = rest + (mid-rest)*progress
        val bottom = cy+20 + (h+175-cy-20)*progress
        ink.color = Color.BLACK
        val r = 20 + 14*progress
        drawRoundRect(mid-half,cy-20,mid+half,bottom,r,r,ink)
        val reveal = PanelMotion.detailsAlpha(progress)
        if (!hidden && reveal < 255) symbol(item,mid-48,cy,1f,255-reveal)
        if (multiple) {
            ink.color = olive
            ink.alpha = 255-reveal
            drawCircle(mid-30,cy,2.5f,ink)
        }
        if (reveal < 255 && !hidden) {
            label(item.short,mid+44,cy+5,14f,46f,Color.argb(255-reveal,214,229,168),true)
        }
        if (reveal > 0) {
            // Fit the whole control group inside the moving panel, including rounded corners.
            val factor = min(2*half/w, (bottom-h)/175f).coerceIn(0f,1f)
            save()
            translate(0f,h)
            scale(factor,factor,mid,0f)
            if (reveal < 255) saveLayerAlpha(0f,0f,w,175f,reveal)
            details(item,w)
            if (reveal < 255) restore()
            restore()
        }
    }
}
