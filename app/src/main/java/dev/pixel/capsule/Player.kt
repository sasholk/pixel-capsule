package dev.pixel.capsule

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.*
import java.lang.ref.WeakReference
import android.media.MediaMetadata as Meta
import android.media.session.MediaController
import android.media.session.PlaybackState as PS
import android.os.SystemClock
import android.text.TextPaint
import android.icu.text.BreakIterator
import android.view.*
import kotlin.math.*

class Player(context:Context, private val resize:()->Unit) : View(context) {
    private val d get() = resources.displayMetrics.density
    private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val olive = 0xffd6e5a8.toInt()
    private var accent = olive
    private var session:MediaController? = null
    private var state:PS? = null
    private var title = ""
    private var artist = ""
    private var duration = 0L
    private var cover: Bitmap? = null
    private var source: WeakReference<Bitmap>? = null
    private var sourceGeneration = 0
    private var previousCover: Bitmap? = null
    private var coverAnimator: ValueAnimator? = null
    private var coverAlpha = 255
    private val petals = Path().apply {
        for (i in 0..11) addCircle(20*cos(i*PI/6).toFloat(), 20*sin(i*PI/6).toFloat(),
            9f, Path.Direction.CW)
        addCircle(0f, 0f, 24f, Path.Direction.CW)
    }
    private val redraw = Runnable { invalidate() }
    private var zoom = 0f
    private var animator:ValueAnimator? = null
    val animating get() = animator != null
    val needsLargeWindow get() = PanelMotion.needsLargeWindow(open, zoom)
    private val artClip = Path()
    private val artRect = RectF()
    private val arrow = Path()
    private val wave = Path()
    private var displayTitle = ""
    private var displayArtist = ""
    private var oldTitle = ""
    private var oldArtist = ""
    private var labels = 1f
    private var labelAnimator: ValueAnimator? = null
    private var direction = 1
    private var pressed = 0f
    private var pressedAt = 0
    private var pressAnimator: ValueAnimator? = null
    var topBar = 0
    var open = false
        private set

    fun bind(controller:MediaController) {
        val initial = session == null
        session=controller
        state=controller.playbackState
        val info=controller.metadata
        val desc = info?.description
        val newTitle = desc?.title?.toString().orEmpty().ifBlank { "YouTube Music" }
        val newArtist = desc?.subtitle?.toString().orEmpty()
        if (title != newTitle || artist != newArtist) {
            oldTitle = displayTitle
            oldArtist = displayArtist
            title = newTitle
            artist = newArtist
            prepareLabels()
            changeLabels(!initial && zoom > 0f)
        }
        duration=info?.getLong(Meta.METADATA_KEY_DURATION) ?: 0
        updateCover(desc?.iconBitmap?.takeUnless { it.isRecycled }, initial)
        invalidate()
    }

    private fun changeLabels(animate: Boolean) {
        labelAnimator?.cancel()
        labels = 1f
        if (!animate || !ValueAnimator.areAnimatorsEnabled()) return
        labels = 0f
        labelAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240L
            interpolator = null
            addUpdateListener { labels = it.animatedFraction; invalidate() }
            start()
        }
    }

    private fun press(button: Int, down: Boolean) {
        if (down) pressedAt = button
        pressAnimator?.cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) { pressed = 0f; return }
        pressAnimator = ValueAnimator.ofFloat(pressed, if (down) 1f else 0f).apply {
            duration = if (down) 90L else 220L
            addUpdateListener { pressed = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    // Own only display-sized opaque copies, never recycle a bitmap owned by MediaSession.
    private fun thumbnail(bitmap: Bitmap): Bitmap {
        val side = (68*d).roundToInt().coerceIn(1,256)
        val result = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val input = if (bitmap.config == Bitmap.Config.HARDWARE)
            requireNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false)) else bitmap
        val crop = min(input.width, input.height)
        val x = (input.width - crop) / 2
        val y = (input.height - crop) / 2
        result.eraseColor(Color.BLACK)
        ink.alpha = 255
        Canvas(result).drawBitmap(input, Rect(x, y, x+crop, y+crop), Rect(0, 0, side, side), ink)
        return result
    }

    private fun accentOf(image: Bitmap?): Int {
        if (image == null) return olive
        val small = Bitmap.createScaledBitmap(image, 8, 8, true)
        val hsv = FloatArray(3)
        var best = .12f
        var hue = -1f
        for (i in 0..63) {
            Color.colorToHSV(small.getPixel(i % 8, i / 8), hsv)
            val vivid = hsv[1] * hsv[2]
            if (vivid > best) { best = vivid; hue = hsv[0] }
        }
        return if (hue >= 0f) Color.HSVToColor(floatArrayOf(hue, .33f, 1f)) else olive
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        fun channel(x: Int, y: Int) = (x + (y - x)*t).roundToInt()
        return Color.rgb(channel(Color.red(a), Color.red(b)), channel(Color.green(a), Color.green(b)),
            channel(Color.blue(a), Color.blue(b)))
    }

    private fun cancelCover() {
        val active = coverAnimator
        coverAnimator = null
        active?.cancel()
        previousCover = null
        coverAlpha = 255
    }

    // If several tracks arrive in quick succession, continue from the actual blended frame.
    private fun currentCover(): Bitmap? {
        if (coverAlpha == 255) return cover
        if (coverAlpha == 0) return previousCover
        val size = (cover ?: previousCover)?.width ?: return null
        val blend = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        artRect.set(0f, 0f, size.toFloat(), size.toFloat())
        Canvas(blend).drawLayers()
        return blend
    }

    private fun updateCover(input: Bitmap?, initial: Boolean) {
        if (input == null && cover == null) return
        if (input != null && source?.get() === input && sourceGeneration == input.generationId) return
        source = input?.let { WeakReference(it) }
        sourceGeneration = input?.generationId ?: 0
        val next = input?.let { runCatching { thumbnail(it) }.getOrNull() }
        // MediaController can return different parcelled copies of the same artwork.
        val unchanged = if (next == null) cover == null else cover?.sameAs(next) == true
        if (unchanged) return
        val from = currentCover()
        val startColor = accent
        val endColor = accentOf(next)
        cancelCover()
        cover = next
        if (initial || !ValueAnimator.areAnimatorsEnabled()) {
            accent = endColor
            return
        }
        previousCover = from
        coverAlpha = 0
        val transition = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220L
            addUpdateListener {
                val t = it.animatedFraction
                coverAlpha = (255*t).roundToInt()
                accent = blend(startColor, endColor, t)
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (coverAnimator !== animation) return
                    coverAnimator = null
                    previousCover = null
                    coverAlpha = 255
                    accent = endColor
                    invalidate()
                }
            })
        }
        coverAnimator = transition
        transition.start()
    }

    // Measure with the same Paint used by Canvas, at bind/resize time only.
    private fun fitLabel(text: String, limit: Float): String {
        if (ink.measureText(text) <= limit) return text
        val space = limit - ink.measureText("…")
        if (space <= 0f) return ""
        val end = ink.breakText(text, true, space, null)
        val clusters = BreakIterator.getCharacterInstance().apply { setText(text) }
        var boundary = if (clusters.isBoundary(end)) end else clusters.preceding(end)
        while (boundary > 0 && ink.measureText(text, 0, boundary) > space) {
            boundary = clusters.preceding(boundary)
        }
        return text.take(boundary.coerceAtLeast(0)).trimEnd() + "…"
    }

    private fun prepareLabels() {
        val limit = max(1f, width/d - 120f)
        ink.typeface = Typeface.DEFAULT_BOLD
        ink.textSize = 18f
        displayTitle = fitLabel(title, limit)
        ink.typeface = Typeface.DEFAULT
        ink.textSize = 14f
        displayArtist = fitLabel(artist, limit)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        prepareLabels()
        wave.rewind()
        wave.moveTo(0f, 0f)
        for (i in 1..(w/d - 125f).toInt()) wave.lineTo(i.toFloat(), 3*sin(i/8f))
    }

    private fun cancelAnimation() {
        val previous = animator
        animator = null // cancel() also dispatches onAnimationEnd synchronously.
        previous?.cancel()
    }

    fun clear() {
        session=null; state=null; title=""; artist=""; cover=null; accent=olive
        displayTitle=""; displayArtist=""
        cancelAnimation()
        cancelCover()
        labelAnimator?.cancel()
        labels = 1f
        pressAnimator?.cancel()
        pressed = 0f
        direction = 1
        source = null
        removeCallbacks(redraw)
        cancelGestures()
        open=false; zoom=0f
        invalidate()
    }

    fun cancelGestures() {
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        touch.onTouchEvent(cancel)
        cancel.recycle()
        control=false
    }

    fun expand(value:Boolean) {
        if(session==null || open==value) return
        cancelAnimation()
        open=value
        if(value) resize()
        val target = if(value) 1f else 0f
        val ms = PanelMotion.durationMs(zoom, target)
        if (ms == 0L || !ValueAnimator.areAnimatorsEnabled()) {
            zoom = target
            if (!value) resize()
            invalidate()
            return
        }
        val next = ValueAnimator.ofFloat(zoom, target).apply {
            duration=ms
            setInterpolator { PanelMotion.ease(it) }
            addUpdateListener {
                zoom=it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animation !== animator) return
                    animator = null
                    zoom = target
                    if (!value) resize()
                    invalidate()
                }
            })
        }
        animator = next
        next.start()
    }

    private fun supports(action:Long) = ((state?.actions ?: 0L) and action)!=0L
    private fun canToggle() = supports(PS.ACTION_PLAY_PAUSE) ||
        supports(if(state.playing) PS.ACTION_PAUSE else PS.ACTION_PLAY)
    private fun toggle() {
        if(!canToggle()) return
        val controls=session?.transportControls ?: return
        if(state.playing) controls.pause() else controls.play()
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private fun userExpand(value: Boolean) {
        if (session == null || value == open) return
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        expand(value)
    }
    private val touch = GestureDetector(context,object:GestureDetector.SimpleOnGestureListener(){
        override fun onDown(e:MotionEvent)=true
        override fun onSingleTapUp(e:MotionEvent):Boolean {
            if(!open) userExpand(true)
            else if(e.y<topBar) userExpand(false)
            else if(!animating && e.x<96*d && e.y<topBar+100*d) openPlayer()
            return true
        }
        override fun onLongPress(e:MotionEvent) {
            if(session==null) return
            expand(false)
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            context.startActivity(Intent(context,QuickActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }).apply { setOnDoubleTapListener(null) }

    private fun openPlayer() {
        val controller = session ?: return
        userExpand(false)
        val allow = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle()
        val sent = controller.sessionActivity?.let {
            runCatching { it.send(context, 0, null, null, null, null, allow) }.isSuccess
        } ?: false
        if (!sent) context.packageManager.getLaunchIntentForPackage(controller.packageName)?.let {
            context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun skip(next: Boolean) {
        if (!supports(if (next) PS.ACTION_SKIP_TO_NEXT else PS.ACTION_SKIP_TO_PREVIOUS)) return
        val controls = session?.transportControls ?: return
        direction = if (next) 1 else -1
        if (next) controls.skipToNext() else controls.skipToPrevious()
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }
    var dismiss: (() -> Unit)? = null
    var cycle: ((Int) -> Unit)? = null
    var otherActivities = 0
        set(value) {
            if (field != value) { field = value; invalidate() }
        }
    private var startX = 0f
    private var down=0f
    private var control=false
    override fun onTouchEvent(e:MotionEvent):Boolean {
        if(e.action==MotionEvent.ACTION_OUTSIDE) { expand(false); return true }
        if(e.action==MotionEvent.ACTION_DOWN) {
            startX=e.x
            down=e.y
            control=open && !animating && down>=topBar+104*d
            if (control) press(if (e.x<width*.35f) -1 else if (e.x>width*.65f) 1 else 0, true)
        }
        if (pressed > 0f || pressAnimator?.isRunning == true)
            if (e.action == MotionEvent.ACTION_UP || e.action == MotionEvent.ACTION_CANCEL) press(pressedAt, false)
        if (e.action == MotionEvent.ACTION_UP && abs(e.x-startX) > max(36*d, abs(e.y-down))) {
            cancelGestures()
            val next = e.x < startX
            if (open) skip(next) else {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                cycle?.invoke(if (next) 1 else -1)
            }
            return true
        }
        if(e.action==MotionEvent.ACTION_UP && abs(e.y-down)>36*d) {
            if (!open && e.y<down && state?.state == PS.STATE_PAUSED) dismiss?.invoke() else userExpand(e.y>down)
            val cancel=MotionEvent.obtain(e)
            cancel.action=MotionEvent.ACTION_CANCEL
            touch.onTouchEvent(cancel)
            cancel.recycle()
            return true
        }
        if(control) {
            if(e.action==MotionEvent.ACTION_UP && open && e.y>=topBar+104*d) {
                when {
                    e.x<width*.35f -> skip(false)
                    e.x>width*.65f -> skip(true)
                    else -> toggle()
                }
            }
        } else touch.onTouchEvent(e)
        return true
    }

    private fun Canvas.drawLayers() {
        fun layer(bitmap: Bitmap?, opacity: Int) {
            ink.color = olive
            ink.alpha = opacity
            if (bitmap == null) drawRect(artRect, ink) else drawBitmap(bitmap, null, artRect, ink)
        }
        if (coverAlpha < 255) layer(previousCover, 255)
        if (coverAlpha > 0) layer(cover, coverAlpha)
    }

    private fun Canvas.art(x:Float,y:Float,r:Float) {
        save()
        artClip.rewind()
        artClip.addCircle(x,y,r,Path.Direction.CW)
        clipPath(artClip)
        artRect.set(x-r,y-r,x+r,y+r)
        drawLayers()
        restore()
        // Black artwork would otherwise dissolve into the black panel.
        ink.color = 0x33ffffff
        ink.style = Paint.Style.STROKE
        ink.strokeWidth = 1f
        drawCircle(x, y, r-.5f, ink)
        ink.style = Paint.Style.FILL
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(redraw)
        super.onDetachedFromWindow()
    }

    override fun onDraw(c:Canvas) = with(c) {
        removeCallbacks(redraw)
        if(session==null) return@with
        scale(d,d)
        val w=width/d
        val h=topBar/d
        val mid=w/2
        val cy=h/2
        ink.color=Color.BLACK
        val half = 72 + (mid - 72) * zoom
        val bottom = cy + 20 + (h + 175 - cy - 20) * zoom
        val radius = 20 + 14 * zoom
        drawRoundRect(mid-half,cy-20,mid+half,bottom,radius,radius,ink)
        val now = SystemClock.elapsedRealtime()
        if (otherActivities > 0) {
            ink.color = olive
            for (i in 0 until otherActivities) drawCircle(mid+21+i*4f,cy,1.45f,ink)
        }
        val details = PanelMotion.detailsAlpha(zoom)
        if (details < 255) {
            val moving = state.playing && ValueAnimator.areAnimatorsEnabled()
            ink.color = accent
            ink.alpha = 255 - details
            if (!state.playing) {
                drawRoundRect(mid+42,cy-6,mid+46,cy+6,1.5f,1.5f,ink)
                drawRoundRect(mid+50,cy-6,mid+54,cy+6,1.5f,1.5f,ink)
            } else for (i in 0..4) {
                val a = if(moving) 6+4*sin(now/180.0+i*1.8).toFloat() else 4f
                drawRoundRect(mid+37+i*5,cy-a,mid+40+i*5,cy+a,2f,2f,ink)
            }
            if (moving && !animating && coverAnimator == null && isAttachedToWindow)
                postOnAnimationDelayed(redraw, 24L)
        }
        // Move one cover between anchors rather than swapping two images mid-transition.
        val artX = mid-49 + (100-mid)*zoom
        val artRadius = 14+20*zoom
        art(artX, cy+(h+53-cy)*zoom, artRadius)
        if (details == 0) return@with
        save()
        clipRect(mid-half,h,mid+half,bottom)
        translate(0f, h - 24 * (1 - zoom))
        val textX = artX + artRadius + 17
        // Scale both axes together so neither the label nor the waveform is cut mid-flight.
        val room = (mid + half - textX - 18f).coerceAtLeast(0f)
        val contentScale = (room / max(1f, w - 120f)).coerceIn(0f, 1f)
        save()
        scale(contentScale, contentScale, textX, 8f)
        ink.textAlign=Paint.Align.LEFT
        fun names(first: String, second: String, shift: Float, opacity: Float) {
            ink.typeface=Typeface.DEFAULT_BOLD
            ink.textSize=18f
            ink.color=Color.WHITE
            ink.alpha=(details*opacity).roundToInt()
            drawText(first,textX+shift,37f,ink)
            ink.typeface=Typeface.DEFAULT
            ink.textSize=14f
            ink.color=Color.LTGRAY
            ink.alpha=(details*opacity).roundToInt()
            drawText(second,textX+shift,59f,ink)
        }
        // Old names leave in 90 ms, new ones arrive from 60 ms, along the skip direction.
        val leave = (labels*240f/90f).coerceIn(0f,1f)
        val arrive = 1f - (1f - ((labels*240f-60f)/180f).coerceIn(0f,1f)).pow(3)
        if (leave < 1f) names(oldTitle,oldArtist,-16f*direction*leave,1f-leave)
        if (arrive > 0f) names(displayTitle,displayArtist,16f*direction*(1f-arrive),arrive)
        val pos=state?.let { LivePolicy.position(it.position,it.lastPositionUpdateTime,
            now,if(it.playing) it.playbackSpeed else 0f,duration) } ?: 0L
        val progress=if(duration>0) pos.toFloat()/duration else 0f
        save()
        translate(textX+1,79f)
        ink.style=Paint.Style.STROKE
        ink.strokeWidth=3.4f
        ink.color=Color.DKGRAY
        ink.alpha=details
        drawPath(wave,ink)
        clipRect(-2f,-6f,(w-125)*progress,6f)
        ink.color=accent
        ink.alpha=details
        drawPath(wave,ink)
        ink.style=Paint.Style.FILL
        restore()
        restore()
        // Reveal the entire control row inside the moving bottom edge.
        val reveal = ((bottom - h - 130f) / 45f).coerceIn(0f, 1f)
        if (reveal > 0f) {
            val y=135f
            val scale = .82f + .18f * reveal
            val centerY = min(y, bottom - h - 34f * scale + 24 * (1 - zoom))
            translate(0f, centerY - y)
            scale(scale, scale, mid, y)
            // Composite the overlapping petals as a single shape during the fade.
            val layer = if (reveal < 1f) saveLayerAlpha(0f, y-31f, w, y+31f,
                (255f * reveal).roundToInt()) else null
            fun squeeze(button: Int) = if (pressedAt == button) 1f - .12f*pressed else 1f
            ink.color=if(canToggle()) accent else Color.GRAY
            save()
            scale(squeeze(0),squeeze(0),mid,y)
            save()
            translate(mid,y)
            drawPath(petals,ink)
            restore()
            fun triangle(x:Float,dir:Float) {
                arrow.rewind()
                arrow.moveTo(x-7*dir,y-10)
                arrow.lineTo(x+9*dir,y)
                arrow.lineTo(x-7*dir,y+10)
                arrow.close()
                drawPath(arrow,ink)
            }
            ink.color=Color.BLACK
            if(state.playing) {
                drawRoundRect(mid-8,y-10,mid-2,y+10,2f,2f,ink)
                drawRoundRect(mid+2,y-10,mid+8,y+10,2f,2f,ink)
            } else triangle(mid,1f)
            restore()
            for(i in -1..1 step 2) {
                val dir=i.toFloat()
                val x=mid+dir*w*.29f
                ink.color=if(supports(if(dir<0) PS.ACTION_SKIP_TO_PREVIOUS else PS.ACTION_SKIP_TO_NEXT))
                    Color.WHITE else Color.DKGRAY
                save()
                scale(squeeze(i),squeeze(i),x,y)
                triangle(x,dir)
                drawRect(x+dir*10-2,y-10,x+dir*10+2,y+10,ink)
                restore()
            }
            if (layer != null) restoreToCount(layer)
        }
        restore()
        if (!animating && coverAnimator == null && state.playing && duration>0 && isAttachedToWindow)
            postOnAnimationDelayed(redraw, 500L)
    }
}
