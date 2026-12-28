package dev.pixel.capsule

import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.content.Context
import android.graphics.*
import android.view.*
import android.widget.Toast
import android.animation.ValueAnimator
import android.view.animation.OvershootInterpolator
import kotlin.math.*

class DemoActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        setContentView(Demo(this))
    }
}

class Demo(context: Context) : View(context) {
    val s = State()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val olive = 0xffd6e5a8.toInt()
    private var zoom = 0f
    private var anim: ValueAnimator? = null
    private val scale get() = minOf(width / 390f, height / 720f)
    private val shift get() = (width - 390 * scale) / 2
    private val hits = mutableListOf<Pair<RectF, () -> Unit>>()
    private var last = SystemClock.elapsedRealtime()
    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        val running = s.running
        s.tick(now - last)
        last = now
        if (running && !s.running) update()
    }
    private fun update() {
        val end = if (s.expanded) 1f else 0f
        if (zoom != end || anim?.isRunning == true) {
            anim?.cancel()
            anim = ValueAnimator.ofFloat(zoom, end).apply {
                duration = if (s.expanded) 330 else 230
                interpolator = OvershootInterpolator(.75f)
                addUpdateListener { zoom = it.animatedValue as Float; invalidate() }
                start()
            }
        }
        invalidate()
    }
    private fun inPanel(x: Float, y: Float) =
        abs(x - 195) < (if (s.expanded) 184 else 86) && y < (if (s.expanded) 248 else 55)
    private fun hit(x: Float, y: Float) = hits.lastOrNull { it.first.contains(x,y) }?.second
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            tick()
            hit(e.x,e.y)?.let { it(); update() }
            return true
        }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (hit(e.x,e.y) == null && inPanel(e.x,e.y)) {
                if(s.idle) s.select(Card.QUICK) else s.expanded = true
                update()
            }
            return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (inPanel(e.x,e.y) && s.card == Card.MUSIC && hit(e.x,e.y)==null) {
                s.playing = !s.playing
                invalidate()
            }
            return true
        }
        override fun onLongPress(e: MotionEvent) {
            if (inPanel(e.x,e.y) && hit(e.x,e.y)==null) {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                s.select(Card.QUICK)
                update()
            }
        }
    })
    private var x0 = 0f
    private var y0 = 0f
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val e = MotionEvent.obtain(event)
        e.setLocation((event.x - shift)/scale, event.y/scale)
        if(e.action == MotionEvent.ACTION_DOWN) { x0=e.x; y0=e.y }
        val dx=e.x-x0
        val dy=e.y-y0
        if(e.action == MotionEvent.ACTION_UP && inPanel(x0,y0) && max(abs(dx),abs(dy))>=36) {
            s.idle=false
            s.swipe(dx,dy)
            update()
            e.action=MotionEvent.ACTION_CANCEL
        }
        gestures.onTouchEvent(e)
        e.recycle()
        return true
    }
    fun Canvas.box(x:Float,y:Float,w:Float,h:Float,color:Int,r:Float=h/2) {
        p.color=color
        drawRoundRect(x,y,x+w,y+h,r,r,p)
    }
    fun Canvas.label(t:String,x:Float,y:Float,size:Float=16f,color:Int=Color.WHITE) {
        p.color=color
        p.textSize=size
        p.textAlign=Paint.Align.CENTER
        p.typeface=Typeface.DEFAULT_BOLD
        drawText(t,x,y-(p.ascent()+p.descent())/2,p)
    }
    fun Canvas.button(x:Float,y:Float,w:Float,t:String,on:Boolean=false,action:()->Unit) {
        box(x,y,w,46f,if(on) olive else 0xff30312c.toInt())
        label(t,x+w/2,y+23,14f,if(on) Color.BLACK else Color.WHITE)
        hits.add(RectF(x,y,x+w,y+48) to action)
    }
    fun registerPlay() { hits.add(RectF(157f,160f,233f,226f) to { s.playing = !s.playing }) }
    fun time():String {
        val sec=(s.remaining+999)/1000
        return "%02d:%02d".format(sec/60,sec%60)
    }
    fun note(msg:String) = Toast.makeText(context,msg,Toast.LENGTH_SHORT).show()
    override fun onDraw(c:Canvas) = with(c) {
        tick()
        hits.clear()
        drawColor(0xff171912.toInt())
        translate(shift,0f)
        scale(scale,scale)
        p.shader=LinearGradient(0f,0f,315f,295f,0xff586044.toInt(),0xffcbd497.toInt(),Shader.TileMode.CLAMP)
        drawRoundRect(0f,0f,390f,304f,35f,35f,p)
        p.shader=null
        if(!s.idle) box(195-75-108*zoom,5f,150+216*zoom,40+198*zoom,Color.BLACK,21+12*zoom)
        if (zoom<.5f) {
            if(s.idle) {
                p.shader=LinearGradient(0f,0f,315f,295f,0xff586044.toInt(),0xffcbd497.toInt(),Shader.TileMode.CLAMP)
                drawRect(104f,0f,286f,56f,p)
                p.shader=null
                box(184f,14f,22f,22f,Color.BLACK)
            } else if(s.card==Card.MUSIC) {
                cover(146f,25f,14f,s.ocean)
                for(i in 0..4) {
                    val h=if(s.playing) 12f+8*sin(SystemClock.elapsedRealtime()/170.0+i).toFloat() else 4f
                    box(232f+i*5,25-h/2,3f,h,olive)
                }
                if(s.playing) postInvalidateDelayed(50)
                if(s.multi) button(149f,60f,92f,time(),false){s.select(Card.GYM)}
            } else label(if(s.card==Card.GYM) time() else s.card.title,195f,29f,13f,olive)
        } else {
            save()
            clipRect(12f,45f,378f,5+238*zoom)
            panel(c)
            restore()
        }
        label("Pixel Capsule",195f,345f,27f)
        label("ДЕМО   /   PIXEL OLIVE",195f,374f,12f,olive)
        Card.entries.forEachIndexed { i,card ->
            button(16f+i%2*184,403f+i/2*53,174f,card.title,!s.idle && s.card==card){ s.select(card) }
        }
        button(16f,615f,174f,"Спокій",s.idle){s.idle=true;s.expanded=false;s.multi=false;s.running=false}
        button(200f,615f,174f,"Дві активності",s.multi){
            s.select(Card.MUSIC);s.expanded=false;s.multi=true
            if(s.remaining==0L) s.remaining=90000
            s.running=true
        }
        label("↔  Картки      ↑  Згорнути      ↓  Відкрити",195f,687f,14f,olive)
        if(s.running) postInvalidateDelayed(200)
        Unit
    }
}
