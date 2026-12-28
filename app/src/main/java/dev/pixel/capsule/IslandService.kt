package dev.pixel.capsule

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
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
    private val music by lazy { Music(this, ::show) }
    private var bound = false
    private var attached = false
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

    private fun show(controller: MediaController?) {
        if(controller == null || !allowed()) {
            view.clear()
            if(attached) { wm.removeViewImmediate(view); attached=false }
            return
        }
        view.bind(controller)
        resize()
        if(!attached) {
            try { wm.addView(view,params); attached=true }
            catch (_:WindowManager.BadTokenException) { view.clear() }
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
        prefs.unregisterOnSharedPreferenceChangeListener(changes)
        unregisterReceiver(screen)
        music.stop()
    }
    override fun onUnbind(intent:Intent):Boolean { release(); return super.onUnbind(intent) }
    override fun onDestroy() { release(); super.onDestroy() }
}
