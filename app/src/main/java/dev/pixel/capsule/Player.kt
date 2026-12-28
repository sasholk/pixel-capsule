package dev.pixel.capsule

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.media.MediaMetadata as Meta
import android.media.session.MediaController
import android.media.session.PlaybackState as PS
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.*
import android.view.animation.OvershootInterpolator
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
    private var zoom = 0f
    private var animator:ValueAnimator? = null
    var topBar = 0
    var open = false
        private set

    fun bind(controller:MediaController) {
        session=controller
        state=controller.playbackState
        val info=controller.metadata
        title=info?.description?.title?.toString().orEmpty().ifBlank { "YouTube Music" }
        artist=info?.description?.subtitle?.toString().orEmpty()
        duration=info?.getLong(Meta.METADATA_KEY_DURATION) ?: 0
        val bitmap=info?.description?.iconBitmap
        if(cover !== bitmap) {
            cover=bitmap
            accent=olive
            if(bitmap!=null && !bitmap.isRecycled) {
                runCatching {
                    val swatch=Bitmap.createScaledBitmap(bitmap,1,1,true)
                        .copy(Bitmap.Config.ARGB_8888,false) ?: return@runCatching
                    val hsv=FloatArray(3)
                    Color.colorToHSV(swatch.getPixel(0,0),hsv)
                    if(hsv[1]>.06f) accent=Color.HSVToColor(floatArrayOf(hsv[0],.33f,1f))
                }
            }
        }
        invalidate()
    }

    fun clear() {
        session=null; state=null; title=""; artist=""; cover=null; accent=olive
        animator?.cancel()
        open=false; zoom=0f
    }

    fun expand(value:Boolean) {
        if(session==null || open==value) return
        animator?.cancel()
        open=value
        if(value) resize()
        animator=ValueAnimator.ofFloat(zoom,if(value) 1f else 0f).apply {
            duration=if(value) 320L else 190L
            interpolator=OvershootInterpolator(.75f)
            addUpdateListener {
                zoom=(it.animatedValue as Float).coerceIn(0f,1f)
                if(!open && zoom==0f && it.animatedFraction>=1f) resize()
                invalidate()
            }
            start()
        }
    }

    private fun supports(action:Long) = ((state?.actions ?: 0L) and action)!=0L
    private fun canToggle() = supports(PS.ACTION_PLAY_PAUSE) ||
        supports(if(state.playing) PS.ACTION_PAUSE else PS.ACTION_PLAY)
    private fun toggle() {
        if(!canToggle()) return
        val controls=session?.transportControls ?: return
        if(state.playing) controls.pause() else controls.play()
    }
    private val touch = GestureDetector(context,object:GestureDetector.SimpleOnGestureListener(){
        override fun onDown(e:MotionEvent)=true
        override fun onDoubleTap(e:MotionEvent):Boolean { toggle(); return true }
        override fun onSingleTapConfirmed(e:MotionEvent):Boolean {
            if(!open) expand(true) else if(e.y<topBar) expand(false)
            return true
        }
        override fun onLongPress(e:MotionEvent) {
            if(session==null) return
            expand(false)
            context.startActivity(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    })
    private var down=0f
    private var control=false
    override fun onTouchEvent(e:MotionEvent):Boolean {
        if(e.action==MotionEvent.ACTION_OUTSIDE) { expand(false); return true }
        if(e.action==MotionEvent.ACTION_DOWN) {
            down=e.y
            control=open && down>=topBar+104*d
        }
        if(e.action==MotionEvent.ACTION_UP && abs(e.y-down)>36*d) {
            expand(e.y>down)
            val cancel=MotionEvent.obtain(e)
            cancel.action=MotionEvent.ACTION_CANCEL
            touch.onTouchEvent(cancel)
            cancel.recycle()
            return true
        }
        if(control) {
            if(e.action==MotionEvent.ACTION_UP && open && e.y>=topBar+104*d) {
                val buttons=session?.transportControls ?: return true
                when {
                    e.x<width*.35f -> if(supports(PS.ACTION_SKIP_TO_PREVIOUS)) buttons.skipToPrevious()
                    e.x>width*.65f -> if(supports(PS.ACTION_SKIP_TO_NEXT)) buttons.skipToNext()
                    else -> toggle()
                }
            }
        } else touch.onTouchEvent(e)
        return true
    }

    private fun Canvas.art(x:Float,y:Float,r:Float) {
        val bmp=cover
        ink.color=olive
        if(bmp==null || bmp.isRecycled) { drawCircle(x,y,r,ink); return }
        save()
        clipPath(Path().apply { addCircle(x,y,r,Path.Direction.CW) })
        drawBitmap(bmp,null,RectF(x-r,y-r,x+r,y+r),ink)
        restore()
    }

    override fun onDraw(c:Canvas) = with(c) {
        if(session==null) return@with
        scale(d,d)
        val w=width/d
        val h=topBar/d
        val mid=w/2
        val cy=h/2
        ink.color=Color.BLACK
        drawRoundRect(mid-72,cy-19,mid+72,cy+19,19f,19f,ink)
        if(zoom<.5f) {
            art(mid-49,cy,14f)
            ink.color=olive
            for(i in 0..4) {
                val a=if(state.playing) 6+4*sin(SystemClock.elapsedRealtime()/180.0+i*1.8).toFloat() else 2f
                drawRoundRect(mid+37+i*5,cy-a,mid+40+i*5,cy+a,2f,2f,ink)
            }
            if(state.playing) postInvalidateDelayed(80)
        }
        if(zoom>0) {
            val half=72+(mid-72)*zoom
            ink.color=Color.BLACK
            drawRoundRect(mid-half,cy,mid+half,h+175*zoom,30f,30f,ink)
            if(zoom>.6f) {
                save()
                clipRect(0f,h,w,h+172*zoom)
                art(51f,h+53,34f)
                ink.textAlign=Paint.Align.LEFT
                fun label(text:String,y:Float,size:Float,color:Int) {
                    ink.color=color; ink.textSize=size
                    drawText(TextUtils.ellipsize(text,ink,max(1f,w-120),TextUtils.TruncateAt.END).toString(),102f,h+y,ink)
                }
                ink.typeface=Typeface.DEFAULT_BOLD
                label(title,37f,18f,Color.WHITE)
                ink.typeface=Typeface.DEFAULT
                label(artist,59f,14f,Color.LTGRAY)
                val pos=state?.let { LivePolicy.position(it.position,it.lastPositionUpdateTime,
                    SystemClock.elapsedRealtime(),if(it.playing) it.playbackSpeed else 0f,duration) } ?: 0L
                val length=(w-125).toInt()
                val progress=if(duration>0) pos.toFloat()/duration else 0f
                for(i in 0 until length) {
                    ink.color=if(i<length*progress) accent else Color.DKGRAY
                    drawCircle(103f+i,h+79+3*sin(i/8f),1.7f,ink)
                }
                val y=h+135
                ink.color=if(canToggle()) accent else Color.GRAY
                for(i in 0..11) drawCircle(mid+20*cos(i*PI/6).toFloat(),y+20*sin(i*PI/6).toFloat(),9f,ink)
                drawCircle(mid,y,24f,ink)
                fun triangle(x:Float,dir:Float) {
                    drawPath(Path().apply {
                        moveTo(x-7*dir,y-10); lineTo(x+9*dir,y); lineTo(x-7*dir,y+10); close()
                    },ink)
                }
                ink.color=Color.BLACK
                if(state.playing) {
                    drawRoundRect(mid-8,y-10,mid-2,y+10,2f,2f,ink)
                    drawRoundRect(mid+2,y-10,mid+8,y+10,2f,2f,ink)
                } else triangle(mid,1f)
                for(dir in listOf(-1f,1f)) {
                    val x=mid+dir*w*.29f
                    ink.color=if(supports(if(dir<0) PS.ACTION_SKIP_TO_PREVIOUS else PS.ACTION_SKIP_TO_NEXT))
                        Color.WHITE else Color.DKGRAY
                    triangle(x,dir)
                    drawRect(x+dir*10-2,y-10,x+dir*10+2,y+10,ink)
                }
                restore()
                if(state.playing && duration>0) postInvalidateDelayed(500)
            }
        }
        Unit
    }
}
