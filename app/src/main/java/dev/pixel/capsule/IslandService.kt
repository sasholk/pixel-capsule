package dev.pixel.capsule

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import android.content.*
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.media.session.MediaController
import android.os.PowerManager
import android.view.Gravity
import android.view.WindowManager
import android.view.WindowManager.LayoutParams as LP
import android.view.accessibility.AccessibilityEvent

class IslandService : AccessibilityService() {
    private val wm by lazy { getSystemService(WindowManager::class.java)!! }
    private val view by lazy { Player(this, ::resize) }
    private val music by lazy { Music(this, ::show, ::detach) }
    private var bound = false
    private var attached = false
    private var exiting = false
    private var transitionId = 0L
    private val params = LP(1,1,LP.TYPE_ACCESSIBILITY_OVERLAY,
        LP.FLAG_NOT_FOCUSABLE or LP.FLAG_NOT_TOUCH_MODAL or LP.FLAG_WATCH_OUTSIDE_TOUCH or
        LP.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        layoutInDisplayCutoutMode = LP.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        setFitInsetsTypes(0)
    }

    private val changes = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> sync() }
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context:Context, intent:Intent) {
            if(intent.action == Intent.ACTION_SCREEN_OFF) music.stop() else sync()
        }
    }

    override fun onServiceConnected() {
        if(!bound) {
            registerReceiver(screen, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }, RECEIVER_NOT_EXPORTED)
            prefs.registerOnSharedPreferenceChangeListener(changes)
            SessionAccess.refresh = ::sync
            SessionAccess.disconnected = { music.stop() }
            bound = true
        }
        sync()
    }

    // SystemUI advertises this action while its panel is open. Never invoke it.
    private fun shadeOpen() = systemActions.any { it.id == GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE }

    override fun onSystemActionsChanged() {
        if (bound) sync()
    }

    private fun allowed() = bound && LivePolicy.visible(
        prefs.getBoolean("enabled",false),getSystemService(PowerManager::class.java)!!.isInteractive,
        getSystemService(KeyguardManager::class.java)!!.isKeyguardLocked,
        resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT,mediaGranted(),shadeOpen())

    private fun sync() { if(allowed()) music.start() else music.stop() }

    private fun cancelPresence() {
        transitionId++
        view.animate().cancel()
        exiting = false
        params.flags = params.flags and LP.FLAG_NOT_TOUCHABLE.inv()
    }

    private fun detach() {
        if (!attached) return
        cancelPresence()
        view.clear()
        attached = false
        wm.removeViewImmediate(view)
    }

    private fun show(controller: MediaController?) {
        val animated = ValueAnimator.areAnimatorsEnabled()
        val change = overlayChange(allowed(), controller != null, attached, exiting, animated)
        when (change) {
            OverlayChange.REMOVE -> return detach()
            OverlayChange.IGNORE -> return
            OverlayChange.REFRESH -> return view.bind(checkNotNull(controller))
            OverlayChange.EXIT -> {
                exiting = true
                val id = ++transitionId
                view.cancelGestures()
                params.flags = params.flags or LP.FLAG_NOT_TOUCHABLE
                wm.updateViewLayout(view, params)
                view.animate().alpha(0f).scaleX(.86f).scaleY(.86f)
                    .setInterpolator(DecelerateInterpolator()).setDuration(110L)
                    .withEndAction { if (id == transitionId && exiting) detach() }.start()
                return
            }
            OverlayChange.RESUME -> {
                cancelPresence()
                view.clear()
            }
            OverlayChange.ENTER -> {
                view.alpha = if (animated) 0f else 1f
                view.scaleX = if (animated) .76f else 1f
                view.scaleY = view.scaleX
            }
        }
        view.bind(checkNotNull(controller))
        resize()
        if (!attached) {
            try { wm.addView(view, params); attached = true }
            catch (_: WindowManager.BadTokenException) { view.clear(); return }
        }
        if (animated) {
            view.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setInterpolator(DecelerateInterpolator()).setDuration(180L).start()
        } else {
            view.alpha = 1f
            view.scaleX = 1f
            view.scaleY = 1f
        }
    }

    private fun resize() {
        val metrics = wm.currentWindowMetrics
        val cut = metrics.windowInsets.displayCutout?.boundingRectTop
        val d = resources.displayMetrics.density
        val w = metrics.bounds.width()
        val lens = if(cut!=null && !cut.isEmpty) cut.centerY() else (24*d).toInt()
        view.topBar = maxOf((48*d).toInt(),lens*2)
        params.width = if(view.needsLargeWindow) w-(24*d).toInt() else minOf((148*d).toInt(),w/2)
        params.height = view.topBar + if(view.needsLargeWindow) (176*d).toInt() else 0
        view.pivotX = params.width / 2f
        view.pivotY = view.topBar / 2f
        if(attached) wm.updateViewLayout(view,params)
    }

    override fun onConfigurationChanged(config:Configuration) {
        super.onConfigurationChanged(config)
        if(bound) { music.stop(); sync() }
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { if(bound) view.expand(false) }
    private fun release() {
        if(!bound) return
        bound=false
        SessionAccess.refresh=null
        SessionAccess.disconnected=null
        prefs.unregisterOnSharedPreferenceChangeListener(changes)
        unregisterReceiver(screen)
        music.stop()
    }
    override fun onUnbind(intent:Intent):Boolean { release(); return super.onUnbind(intent) }
    override fun onDestroy() { release(); super.onDestroy() }
}
