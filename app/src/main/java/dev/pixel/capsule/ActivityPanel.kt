package dev.pixel.capsule

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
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
import kotlin.math.roundToInt

class ActivityPanel(
    context: Context,
    resize: () -> Unit,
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
    private val muted = 0xffc5ccb6.toInt()
    private class Face(var item: LiveItem, var hidden: Boolean) {
        var body: StaticLayout? = null
        var sender = ""
    }
    private var face: Face? = null
    private var previous: Face? = null
    private val current get() = face?.item
    private var swap: ValueAnimator? = null
    private var swapMs = SWAP_MS
    /** The same exercise goes on: only the part under its sets is exchanged. */
    private var partly = false
    /** Side the next content comes from: 1 is the right one. */
    private var turn = 1
    private val hold = Runnable {
        if (!tracking) return@Runnable
        tracking = false
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        collapse()
        context.startActivity(Intent(context, QuickActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    private var repeated = false
    /** A held plus or minus keeps counting. */
    private val repeat = object : Runnable {
        override fun run() {
            val command = pressed?.takeIf { tracking && it in STEPS } ?: return
            repeated = true
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            action(command)
            postDelayed(this, 120L)
        }
    }
    private var multiple = false
    private val hits = mutableListOf<Pair<RectF, String>>()
    /** Height of the open card below the camera row. It never changes while the card is partly open. */
    var depth = CARD
        private set
    // Nothing to show: only the touch zone around the camera remains.
    val hidden get() = face?.hidden == true
    private val motion = Unfold(this, HIDDEN, resize)
    private var tracking = false
    private var pressed: String? = null
    private var startX = 0f
    private var startY = 0f
    var topBar = 0
    val open get() = motion.open
    val animating get() = motion.animating || swap != null
    val needsLargeWindow get() = motion.large
    val compactWidth get() = when (max(motion.rest.value, motion.rest.target)) {
        in 0f..HIDDEN -> 96
        in 0f..NORMAL -> 148
        else -> 200
    }

    /** [over] is true when another capsule of the normal size still lies underneath. */
    fun bind(item: LiveItem, count: Int, over: Boolean = false) {
        val before = face
        val hide = item.kind == "quick" && count < 2
        val rest = if (hide) HIDDEN else if (item.kind == "message") WIDE else NORMAL
        if (before?.item?.kind != item.kind || before.item.finished != item.finished) tracking = false
        if (before == null) motion.rest.snap(if (over) NORMAL else rest)
        if (before == null || before.item.kind != item.kind) {
            face = Face(item, hide)
            if (before != null) {
                // The result takes the place of the workout card without closing it.
                if (item.result == null || before.item.gym == null) motion.expand(false)
                turn = 1
                change(before)
            }
        } else {
            val old = before.item.gym
            val new = item.gym
            // Numbers and the clock change in place, and a change of the whole card is not interrupted.
            if (old != null && new != null && motion.open && motion.y > 0f && old.scene != new.scene && (swap == null || partly))
                change(Face(before.item, before.hidden), old.name == new.name)
            if (before.item != item) before.body = null
            before.item = item
            before.hidden = hide
        }
        if (motion.y == 0f) depth = height(item)
        multiple = count > 1
        motion.rest(rest)
        contentDescription = "${item.title}, ${item.value}"
        invalidate()
    }

    private fun stopSwap() {
        val running = swap
        swap = null
        running?.cancel()
        previous = null
        partly = false
        swapMs = SWAP_MS
    }

    private fun change(old: Face, part: Boolean = false) {
        stopSwap()
        if (!ValueAnimator.areAnimatorsEnabled()) return
        previous = old
        partly = part
        swapMs = 0f
        swap = ValueAnimator.ofFloat(0f, SWAP_MS).apply {
            duration = SWAP_MS.toLong()
            interpolator = null
            addUpdateListener { swapMs = it.animatedValue as Float; invalidate() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (swap !== animation) return
                    stopSwap()
                    invalidate()
                }
            })
            start()
        }
    }

    fun clear() {
        stopSwap()
        motion.clear()
        face = null
        contentDescription = null
        tracking = false
        removeCallbacks(hold)
        removeCallbacks(repeat)
        invalidate()
    }

    fun collapse() = expand(false)

    /** Shrinks to the size shared with the music capsule that fades in above. */
    fun leave() {
        collapse()
        motion.rest(NORMAL)
    }

    fun expand(show: Boolean) {
        if (show && !open && current?.pad != null) action("open")
        val item = current ?: return
        if (show) depth = height(item)
        motion.expand(show)
    }

    private val LiveItem.clock get() = kind == "timer" || kind == "watch"
    private val LiveItem.twoButtons get() = if (clock) !finished else action != null

    /** Cards that draw their own buttons. */
    private val LiveItem.own get() = gym != null || pad != null || result != null

    private fun height(item: LiveItem) = if (item.gym != null || item.result != null) GYM else CARD

    private fun buttonAt(x: Float, y: Float, item: LiveItem): String? {
        val w = width / dp
        if (item.own) return if (!motion.ready) null else
            hits.firstOrNull { it.first.contains(x/dp, (y-topBar)/dp) }?.second
        if (motion.ready && item.kind == "message" && (y-topBar)/dp in 4f..100f && x/dp in 12f..w-12f) return "chat"
        if (!motion.ready || (y-topBar)/dp !in 107f..155f || x/dp !in 16f..w-16f) return null
        return when {
            !item.twoButtons -> if (item.clock) "reset" else "dismiss"
            x/dp < w/2 - 4 -> if (item.clock) "toggle" else "act"
            x/dp > w/2 + 4 -> if (item.clock) "reset" else "dismiss"
            else -> null
        }
    }

    private fun send(command: String) {
        turn = if (command == "prev") -1 else 1
        action(command)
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
        // The card may redraw under the finger, so a tap means what was there when it began.
        val armed = pressed
        if (event.actionMasked != MotionEvent.ACTION_MOVE) {
            removeCallbacks(hold)
            removeCallbacks(repeat)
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
                repeated = false
                val delay = ViewConfiguration.getLongPressTimeout().toLong()
                if (pressed == null || !item.own) postDelayed(hold, delay)
                else if (pressed in STEPS) postDelayed(repeat, delay)
            }
            MotionEvent.ACTION_MOVE ->
                if (max(abs(event.x-startX), abs(event.y-startY)) > slop) {
                    removeCallbacks(hold)
                    removeCallbacks(repeat)
                }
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
                if (repeated) return true
                val dx = abs(event.x-startX)
                val dy = abs(event.y-startY)
                when {
                    dx > dy && dx >= 36*dp -> if (!hidden) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        val next = event.x < startX
                        if (open && item.gym != null) send(if (next) "next" else "prev") else cycle(if (next) 1 else -1)
                    }
                    dy >= dx && dy >= 36*dp && hidden && !open -> if (event.y > startY) action("shade")
                    dy >= dx && dy >= 36*dp -> expand(event.y > startY)
                    max(dx,dy) > slop -> return true
                    !open || (startY <= topBar && event.y <= topBar) -> performClick()
                    else -> {
                        val command = armed ?: return true
                        if (buttonAt(event.x, event.y, item) == command) {
                            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            send(command)
                        }
                    }
                }
            }
        }
        return true
    }

    private fun Canvas.symbol(item: LiveItem, x: Float, y: Float, size: Float, opacity: Int = 255, tint: Int = olive) {
        save()
        translate(x,y)
        scale(size,size)
        ink.color = tint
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
            "gym", "result" -> {
                drawLine(-4f,0f,4f,0f,ink)
                ink.strokeWidth = 3f
                for (side in -1..1 step 2) {
                    drawLine(side*4.5f,-6f,side*4.5f,6f,ink)
                    drawLine(side*8.5f,-3.5f,side*8.5f,3.5f,ink)
                }
            }
            "torch" -> {
                drawRoundRect(-5f,-10f,5f,-5f,1f,1f,ink)
                drawLine(-5f,-5f,-3f,-1f,ink)
                drawLine(5f,-5f,3f,-1f,ink)
                drawRoundRect(-3f,-1f,3f,10f,1f,1f,ink)
                drawLine(0f,2f,0f,4f,ink)
            }
            "note" -> {
                drawCircle(-5f,6f,3f,ink)
                drawCircle(5f,4f,3f,ink)
                drawLine(-2f,6f,-2f,-6f,ink)
                drawLine(-2f,-6f,8f,-8f,ink)
                drawLine(8f,-8f,8f,4f,ink)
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

    private fun Canvas.message(face: Face, w: Float) {
        val item = face.item
        val text = face.body?.takeIf { it.width == (w-48).toInt() } ?: run {
            face.sender = TextUtils.ellipsize(item.title, TextPaint().apply {
                typeface = Typeface.DEFAULT_BOLD; textSize = 16f }, w-110, TextUtils.TruncateAt.END).toString()
            StaticLayout.Builder.obtain(item.value, 0, item.value.length,
            TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 18f; color = Color.WHITE }, (w-48).toInt())
            .setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).build().also { face.body = it }
        }
        if (pressed == "chat") {
            ink.color = 0x22ffffff
            drawRoundRect(12f,6f,w-12,100f,20f,20f,ink)
        }
        label(face.sender,24f,34f,16f,w-110,olive)
        label("Чат ›",w-44,34f,14f,48f,muted,true)
        save()
        translate(24f,46f)
        text.draw(this)
        restore()
    }

    private fun Canvas.tile(left: Float, top: Float, right: Float, bottom: Float, text: String, command: String?,
                            primary: Boolean = false, size: Float = 16f) {
        val r = min(24f, (bottom-top)/2)
        ink.color = if (primary) olive else surface
        drawRoundRect(left,top,right,bottom,r,r,ink)
        if (command != null && command == pressed) {
            ink.color = if (primary) 0x33000000 else 0x33ffffff
            drawRoundRect(left,top,right,bottom,r,r,ink)
        }
        if (command != null) hits.add(RectF(left,top,right,bottom) to command)
        label(text,(left+right)/2,(top+bottom)/2+size*.35f,size,right-left-12,if (primary) Color.BLACK else Color.WHITE,true)
    }

    private fun Canvas.stepper(left: Float, right: Float, value: String, unit: String, command: String) {
        ink.color = 0xff1d2217.toInt()
        drawRoundRect(left,98f,right,228f,24f,24f,ink)
        tile(left+8,106f,right-8,146f,value,"type$command",size = 32f)
        label(unit,(left+right)/2,162f,13f,right-left-16,muted,true)
        val mid = (left+right)/2
        tile(left+8,170f,mid-3,220f,"−","$command-",size = 24f)
        tile(mid+3,170f,right-8,220f,"+","$command+",size = 24f)
    }

    private val GymCard.scene get() = listOf(name, cursor, done, rest != null, next != null, editing, extra)

    /** [from] is the set that was current before, while the highlight is still on its way. */
    private fun Canvas.gym(card: GymCard, w: Float, from: Int = card.cursor) {
        hits.clear()
        val mid = w/2
        val laps = card.load == Load.LAPS
        label(card.name + if (card.light) " · лайт" else "",mid,26f,18f,w-124,Color.WHITE,true)
        hits.add(RectF(64f,0f,w-64,42f) to "list")
        for ((x, sign, command) in listOf(Triple(36f,"‹","prev"), Triple(w-36,"›","next"))) {
            val works = if (command == "prev") card.before else card.after
            label(sign,x,28f,26f,40f,if (works) olive else 0xff4a5040.toInt(),true)
            if (works) hits.add(RectF(x-24,0f,x+24,44f) to command)
        }
        val cell = (w-32+6)/card.sets.size
        val last = card.sets.lastIndex
        val sliding = from != card.cursor && from <= last && card.cursor <= last
        val at = if (sliding) card.cursor + (from-card.cursor)*(1-PanelMotion.arriving(swapMs)) else card.cursor.toFloat()
        card.sets.forEachIndexed { i, _ ->
            ink.color = if (i < card.done) 0xff3f4a2a.toInt() else 0xff1d2217.toInt()
            drawRoundRect(16+i*cell,44f,16+i*cell+cell-6,90f,14f,14f,ink)
        }
        if (card.cursor <= last) {
            ink.color = olive
            drawRoundRect(16+at*cell,44f,16+at*cell+cell-6,90f,14f,14f,ink)
        }
        card.sets.forEachIndexed { i, planned ->
            val now = i == card.cursor
            val set = if (now) card.current else planned
            val left = 16+i*cell
            val color = if (abs(i-at) < .5f) Color.BLACK else if (i < card.done) olive else muted
            label(GymBook.number(set.weight),left+cell/2-3,64f,16f,cell-12,color,true)
            label(if (laps) GymText.laps(set) else "× ${set.reps}${set.note}",left+cell/2-3,81f,13f,cell-12,color,true)
            if (i < card.done) hits.add(RectF(left,42f,left+cell-6,92f) to "edit$i")
            else if (card.editing) hits.add(RectF(left,42f,left+cell-6,92f) to "back")
        }
        val rest = card.rest
        when {
            card.next != null && !card.editing -> {
                label("Наступного разу " + card.next.joinToString(" · ") { GymBook.number(it.weight) },mid,122f,16f,w-40,Color.WHITE,true)
                if (card.light) label("Лайт не змінює план",mid,168f,16f,w-40,muted,true) else {
                    tile(16f,138f,mid-3,188f,"Важче","harder",card.harder)
                    tile(mid+3,138f,w-16,188f,"Так само","same",!card.harder)
                }
                if (rest != null) label("Відпочинок ${GymBook.clock(rest)}",mid,219f,16f,w-40,muted,true)
                tile(16f,238f,w*.4f,290f,"Ще підхід","extra")
                tile(w*.4f+8,238f,w-16,290f,if (card.finish) "Завершити" else "Наступна вправа","following",true,17f)
            }
            rest != null && !card.editing -> {
                label(GymBook.clock(rest),mid,172f,68f,w-60,Color.WHITE,true)
                ink.color = surface
                drawRoundRect(16f,198f,w-16,204f,3f,3f,ink)
                ink.color = olive
                drawRoundRect(16f,198f,16+(w-32)*(rest.toFloat()/card.restOf).coerceAtMost(1f),204f,3f,3f,ink)
                card.was?.let { label("Було ${GymBook.number(it.weight)}" + if (laps) " " + GymText.laps(it) else " × ${it.reps}",mid,226f,15f,w-40,muted,true) }
                tile(16f,238f,96f,290f,"+30 с","more")
                tile(104f,238f,w-16,290f,"Почати ${GymBook.number(card.current.weight)}" +
                    if (laps) " " + GymText.laps(card.current) else " × ${card.current.reps}","skip",true,17f)
            }
            else -> {
                val weight = GymBook.number(card.current.weight)
                val unit = (if (laps) GymText.laps(card.current) else card.load.unit) + (card.was?.let { ", було ${GymBook.number(it.weight)}" } ?: "")
                if (laps) stepper(16f,w-16,weight,unit,"w") else {
                    stepper(16f,mid-5,weight,unit,"w")
                    stepper(mid+5,w-16,"${card.current.reps}",card.was?.let { "повторень, було ${it.reps}" } ?: "повторень","r")
                }
                if (card.editing) tile(16f,238f,mid-4,290f,if (card.dropping) "Точно видалити" else "Видалити","drop")
                else if (card.extra) tile(16f,238f,mid-4,290f,"Не треба","extra")
                val same = card.editing && card.sets[card.cursor] == card.current
                tile(if (card.editing || card.extra) mid+4 else 16f,238f,w-16,290f,
                    if (same) "Назад" else if (card.editing) "Зберегти" else "Готово",if (same) "back" else "ok",true,17f)
            }
        }
    }

    private fun fit(text: String, size: Float, limit: Float) = TextUtils.ellipsize(text,
        TextPaint().apply { typeface = Typeface.DEFAULT_BOLD; textSize = size }, limit, TextUtils.TruncateAt.END).toString()

    private fun Canvas.pad(pad: Pad, w: Float) {
        hits.clear()
        fun key(left: Float, top: Float, right: Float, bottom: Float, command: String, icon: LiveItem, x: Float, lit: Boolean) {
            tile(left,top,right,bottom,"",command,lit)
            symbol(icon,x,(top+bottom)/2,1.1f,tint = if (lit) Color.BLACK else olive)
        }
        key(16f,4f,w-16,68f,"workout",GYM_ICON,52f,true)
        label("Тренування",84f,32f,17f,w-124,Color.BLACK)
        label(fit(pad.day,14f,w-124),84f,52f,14f,w-124,Color.BLACK)
        val keys = buildList {
            if (pad.torch != null) add(Key("torch", TORCH_ICON, "Ліхтарик", pad.torch))
            if (pad.music) add(Key("music", NOTE_ICON, "Музика"))
            if (pad.plug != null) add(Key("plug", PLUG_ICON, pad.plug, pad.plugOn))
            add(Key("all", ALL_ICON, "Усі дії"))
        }
        val cell = (w-32+8)/keys.size
        keys.forEachIndexed { i, it ->
            val left = 16+i*cell
            val mid = left+(cell-8)/2
            key(left,80f,left+cell-8,136f,it.command,it.icon,mid,it.lit)
            label(fit(it.name,13f,cell-8),mid,156f,13f,cell-8,muted,true)
        }
    }

    private fun Canvas.result(item: LiveItem, result: GymResult, w: Float) {
        hits.clear()
        label(fit(item.title,16f,w-48),24f,24f,16f,w-48,olive)
        label(item.value,24f,58f,24f,w-48,Color.WHITE)
        val lines = result.lines.let { if (it.size > 5) it.take(4) + Triple("і ще ${it.size-4}","",false) else it }
        lines.forEachIndexed { i, (name, note, good) ->
            val y = 92f+i*30
            ink.typeface = Typeface.DEFAULT_BOLD
            ink.textSize = 15f
            val right = ink.measureText(note)
            label(fit(name,16f,w-64-right),24f,y,16f,w-64-right,if (note.isEmpty()) muted else Color.WHITE)
            label(note,w-24-right,y,15f,right+1,if (good) olive else muted)
        }
        tile(16f,238f,w*.4f,290f,"Закрити","dismiss")
        tile(w*.4f+8,238f,w-16,290f,"Прогрес","progress",true,17f)
    }

    private fun Canvas.details(face: Face, w: Float) {
        val item = face.item
        item.result?.let { return result(item,it,w) }
        item.pad?.let { return pad(it,w) }
        item.gym?.let { return gym(it,w) }
        if (item.kind == "message") return message(face, w)
        label(if (item.finished) "Час вийшов" else item.title,24f,34f,16f,w-126,olive)
        label(item.value,22f,84f,if (item.clock) 48f else 36f,w-124,Color.WHITE)
        ink.color = surface
        drawCircle(w-54,54f,32f,ink)
    }

    private fun Canvas.buttons(item: LiveItem, w: Float) {
        val mid = w/2
        val close = if (item.clock) "Скинути" else "Закрити"
        if (item.twoButtons) {
            button(16f,mid-4,item.action ?: if (item.running) "Пауза" else "Старт",true)
            button(mid+4,w-16,close,false)
        } else button(16f,w-16,close,item.clock)
    }

    private inline fun Canvas.fade(opacity: Float, w: Float, h: Float, draw: () -> Unit) {
        if (opacity <= 0f) return
        val layer = if (opacity < 1f) saveLayerAlpha(0f,0f,w,h,(255*opacity).roundToInt()) else save()
        draw()
        restoreToCount(layer)
    }

    private fun rows(item: LiveItem) = if (item.gym != null) listOf(-24f,42f,SETS,233f,depth)
        else if (item.pad != null) listOf(-24f,74f,depth) else listOf(-24f,70f,236f,depth)

    private fun Canvas.face(face: Face, half: Float, w: Float, h: Float) {
        val item = face.item
        val mid = w/2
        val cy = h/2
        val x = motion.x
        val y = motion.y.coerceAtMost(1f)
        val message = item.kind == "message"
        val own = item.own
        val compact = if (face.hidden) 0f else PanelMotion.compactAlpha(x)
        val details = PanelMotion.detailsAlpha(y)
        val old = previous?.takeIf { partly }?.item?.gym
        if (own && y < 1f) rows(item).zipWithNext().forEachIndexed { row, (top, bottom) ->
            fade(PanelMotion.rowAlpha(y,row),w,h+depth) {
                translate(0f,h-24*(1-y))
                clipRect(0f,top,w,bottom)
                details(face,w)
            }
        } else if (old != null && item.gym != null) {
            translate(0f,h)
            fade(PanelMotion.leaving(swapMs),w,depth) { clipRect(0f,SETS,w,depth); gym(old,w) }
            // The new card is drawn last, so only its buttons can be touched.
            fade(PanelMotion.arriving(swapMs),w,depth) { clipRect(0f,SETS,w,depth); gym(item.gym,w) }
            save()
            clipRect(0f,0f,w,SETS)
            gym(item.gym,w,old.cursor)
            restore()
            translate(0f,-h)
        } else fade(details,w,h+depth) {
            translate(0f,h-24*(1-y))
            details(face,w)
        }
        if (!own) fade(PanelMotion.controlsAlpha(y),w,h+depth) {
            translate(0f,h)
            buttons(item,w)
        }
        val iconX = mid-half+24
        if (message || own) {
            if (compact > 0f) symbol(item,iconX,cy,1f,(255*compact).roundToInt())
        } else {
            // One icon travels between both layouts instead of fading in place.
            val shown = if (face.hidden) details else 1f
            if (shown > 0f) symbol(item,iconX+(w-54-iconX)*x,cy+(h+54-cy)*y,1f+.55f*x,(255*shown).roundToInt())
        }
        if (compact > 0f) label(item.short,mid+if (message) 52 else 44,cy+5,14f,if (message) 60f else 46f,
            Color.argb((255*compact).roundToInt(),214,229,168),true)
    }

    override fun onDraw(canvas: Canvas) = with(canvas) {
        val face = face ?: return@with
        val rest = motion.rest.value.coerceAtLeast(HIDDEN)
        if (hidden && motion.y == 0f && rest == HIDDEN) return@with
        scale(dp,dp)
        val w = width / dp
        val h = topBar / dp
        val mid = w/2
        val cy = h/2
        val half = min(mid, rest + (mid-rest)*motion.x)
        val bottom = cy+20 + (h+depth-cy-20)*motion.y
        ink.color = Color.BLACK
        val r = 20 + 14*motion.x
        drawRoundRect(mid-half,cy-20,mid+half,bottom,r,r,ink)
        clipRect(mid-half,cy-20,mid+half,bottom)
        if (multiple) {
            ink.color = olive
            ink.alpha = (255*PanelMotion.compactAlpha(motion.x)).roundToInt()
            drawCircle(mid-30,cy,2.5f,ink)
        }
        if (partly) return@with face(face,half,w,h)
        previous?.let {
            val out = PanelMotion.leaving(swapMs)
            fade(out,w,h+depth) { translate(-12*turn*(1-out),0f); face(it,half,w,h) }
        }
        hits.clear() // The leaving card is only a picture.
        val arrive = PanelMotion.arriving(swapMs)
        fade(arrive,w,h+depth) { translate(12*turn*(1-arrive),0f); face(face,half,w,h) }
    }

    private class Key(val command: String, val icon: LiveItem, val name: String, val lit: Boolean = false)

    private companion object {
        val STEPS = setOf("w-", "w+", "r-", "r+")
        val GYM_ICON = LiveItem("gym", "", "")
        val TORCH_ICON = LiveItem("torch", "", "")
        val NOTE_ICON = LiveItem("note", "", "")
        val PLUG_ICON = LiveItem("grid", "", "")
        val ALL_ICON = LiveItem("quick", "", "")
        const val HIDDEN = 20f
        const val NORMAL = 72f
        const val WIDE = 98f
        const val SWAP_MS = 240f
        const val CARD = 175f
        const val GYM = 306f
        const val SETS = 94f
    }
}
