package dev.pixel.capsule

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.SearchManager
import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import android.content.*
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.media.AudioManager
import android.media.session.MediaController
import android.os.PowerManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.view.HapticFeedbackConstants
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams as LP
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast

class IslandService : AccessibilityService() {
    private val wm by lazy { getSystemService(WindowManager::class.java)!! }
    private val view: Player by lazy { Player(this, ::resizeMusic).also {
        it.cycle = ::cycle
        it.dismiss = { music.dismissPaused() }
    } }
    private val panel by lazy { ActivityPanel(this, ::resizePanel, ::cycle, ::act) }
    private val connections by lazy { Connections(this, ::connection) }
    private val handler = Handler(Looper.getMainLooper())
    private val tick = Runnable { render() }
    private val events = mutableMapOf<String, Pair<LiveItem, Long>>()
    private var controller: MediaController? = null
    private var panelAttached = false
    private var selected = ""
    private var pinned: String? = null
    private var quickUntil = 0L
    private var prioritizeFlash = false
    private var completed = false
    private var message: Message? = null
    private var outage: Outage? = null
    private var hiddenOutage: Outage? = null
    private var choices = emptyList<LiveItem>()
    private var awake = true
    private val music: Music by lazy { Music(this, ::show, ::musicStopped).also { it.holding = { attached && view.open } } }
    private var bound = false
    private var attached = false
    private var exiting = false
    private var claimedAt = 0L
    private var resultAt = 0L
    private var pad = Pad()
    private val torch by lazy { Torch(this) { if (bound) render() } }
    private var plug: PlugSwitch? = null
    private var transitionId = 0L
    // The previous capsule stays below the new one until the new one is opaque.
    private var leaving: View? = null
    private val dropLeaving = Runnable { finishLeaving() }
    private val params = LP(1,1,LP.TYPE_ACCESSIBILITY_OVERLAY,
        LP.FLAG_NOT_FOCUSABLE or LP.FLAG_NOT_TOUCH_MODAL or LP.FLAG_WATCH_OUTSIDE_TOUCH or
        LP.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        layoutInDisplayCutoutMode = LP.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        setFitInsetsTypes(0)
        // The system would otherwise slide the window to its new place on every resize.
        setCanPlayMoveAnimation(false)
    }

    private val panelParams = LP().apply { copyFrom(params) }
    private val changes = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            "timer", "watch", "gym" -> render()
            "power", "audio", "car" -> { events.remove(key); render() }
            "telegram" -> dropMessage()
            "gridCache" -> render()
            "signal", "signalQuiet", "plugs", "gymDate", "gymDay", "gymIndex", "gymAt", "gymRest", "gymLight", "gymVersion", "hush", "hushEnd",
            "copyUri", "copyAt", "copyHash", "copyFailed" -> {}
            else -> sync()
        }
    }
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context:Context, intent:Intent) {
            awake = intent.action != Intent.ACTION_SCREEN_OFF
            // Timers of this process stop while the phone sleeps.
            if (!awake) Backup.now(this@IslandService)
            sync()
        }
    }

    override fun onServiceConnected() {
        if(!bound) {
            registerReceiver(screen, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            // SystemUI sends the unlock from its own uid, so an unexported receiver never gets it.
            }, RECEIVER_EXPORTED)
            prefs.registerOnSharedPreferenceChangeListener(changes)
            SessionAccess.refresh = ::sync
            SessionAccess.disconnected = { dropMessage(); music.stop() }
            SessionAccess.posted = ::receive
            SessionAccess.removed = { key ->
                if (message?.key == key && !readingMessage()) dropMessage()
            }
            bound = true
            torch.start()
            Backup.now(this)
            Hush.check(this)
        }
        sync()
    }

    // SystemUI advertises this action while its panel is open. Never invoke it.
    private fun shadeOpen() = systemActions.any { it.id == GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE }

    private fun finishFling() {
        if (SystemClock.elapsedRealtime() - claimedAt !in 500L..1000L || !allowed()) return
        claimedAt = 0L
        performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    }

    override fun onSystemActionsChanged() {
        if (bound) sync()
        // A busy system opens the shade for a moment and then drops the fling.
        finishFling()
    }

    private fun allowed() = bound && awake && LivePolicy.visible(
        prefs.getBoolean("enabled",false),getSystemService(PowerManager::class.java)!!.isInteractive,
        getSystemService(KeyguardManager::class.java)!!.isKeyguardLocked,
        resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT,true,shadeOpen())

    private fun sync() {
        if (!allowed()) {
            connections.stop()
            music.stop()
            return
        }
        connections.start()
        if (mediaGranted()) music.start() else music.stop()
        render()
    }

    private fun musicStopped() {
        controller = null
        detach()
        render()
    }

    private fun show(controller: MediaController?) {
        this.controller = controller
        render(rebind = true)
    }

    private fun connection(kind: String, item: LiveItem?) {
        if (item == null) events.remove(kind)
        else if (allowed() && prefs.getBoolean(kind, true)) {
            flash(item, 4500L)
        }
        render()
    }

    private fun readingMessage() = panelAttached && panel.open && selected == "message"

    // An event must not replace a card under the user's finger.
    private fun cardOpen() = (panelAttached && panel.open) || (attached && view.open)

    private fun flash(item: LiveItem, ms: Long) {
        if (cardOpen()) return
        prioritizeFlash = true
        events[item.kind] = item to (SystemClock.elapsedRealtime() + ms)
    }

    private fun receive(next: Message) {
        // Never swap the chat under an open card or reply: the text must go where the user is looking.
        if (!allowed() || cardOpen() || ReplyActivity.active) return
        message = next
        flash(next.item, 5000L)
        render()
    }

    private fun dropMessage() {
        message = null
        events.remove("message")
        render()
    }

    private fun gridItem(): LiveItem? {
        if (!Grid.configured(this)) return null
        Grid.refresh(this)
        val (next, item) = Grid.current(this) ?: run { outage = null; return null }
        if (next == hiddenOutage) return null
        if (next != outage) {
            outage = next
            flash(item, 4500L)
        }
        return item
    }

    private fun cycle(step: Int) {
        if (choices.size < 2) return
        prioritizeFlash = false
        pinned = Activities.cycle(choices, selected, step)
        quickUntil = SystemClock.elapsedRealtime() + 5000L
        render()
    }

    private fun act(command: String) {
        if (command == "shade") performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        // The system is already dragging its shade. Help only if that fling falls short.
        else if (command == "claimed") {
            claimedAt = SystemClock.elapsedRealtime()
            handler.postDelayed(::finishFling, 500L)
        }
        else if (selected == "quick") {
            when (command) {
                "open" -> openPad()
                "torch" -> torch.toggle()
                "plug" -> plug?.press()
                "workout" -> leave(GymActivity.intent(this).putExtra("next", true))
                "music" -> playMusic()
                else -> leave(Intent(this, QuickActivity::class.java))
            }
        } else if (selected == "gym") {
            if (command == "list") {
                panel.collapse()
                startActivity(GymActivity.intent(this))
            } else if (command.startsWith("type")) {
                panel.collapse()
                SetActivity.done = { if (panelAttached && selected == "gym") panel.expand(true) }
                startActivity(Intent(this, SetActivity::class.java).putExtra("reps", command == "typer")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            } else {
                // Finishing redraws at once, so its result has to be there before.
                val result = if (command == "following" && Workout.card(this)?.finish == true) Workout.result(this) else null
                if (result != null) {
                    events["result"] = result to (SystemClock.elapsedRealtime() + 4500L)
                    resultAt = SystemClock.elapsedRealtime()
                    prioritizeFlash = true
                }
                Workout.tap(this, command)
                if (result != null && Workout.active(this)) events.remove("result")
            }
        } else if (selected == "result" && SystemClock.elapsedRealtime() - resultAt < 700L) {
            // Its buttons appear right under the finger that has just finished the workout.
        } else if (command == "progress") {
            events.remove(selected)
            leave(GymActivity.intent(this).putExtra("tab", 1))
            render()
        } else if (command == "chat") {
            if (!Messages.open(this, message ?: return))
                return Toast.makeText(this, "Цей чат не відкрити звідси. Відкрий Telegram.", Toast.LENGTH_LONG).show()
            panel.collapse()
            dropMessage()
        } else if (command == "act") {
            ReplyActivity.pending = message ?: return
            startActivity(Intent(this, ReplyActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            dropMessage()
        } else if (command == "dismiss") {
            if (selected == "grid") hiddenOutage = outage
            events.remove(selected)
            render()
        } else Clocks.action(this, selected, command)
    }

    /** An empty search is the documented way to ask a player for any music. */
    private fun playMusic() {
        // Without access to sessions only the sound itself tells that something plays.
        val playing = controller?.playbackState.playing ||
            !mediaGranted() && getSystemService(AudioManager::class.java)?.isMusicActive == true
        val any = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).setPackage(LivePolicy.YTM)
            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*").putExtra(SearchManager.QUERY, "")
            .takeIf { !playing && it.resolveActivity(packageManager) != null }
        (any ?: packageManager.getLaunchIntentForPackage(LivePolicy.YTM))?.let(::leave)
    }

    private fun openPad() {
        val first = Shelly.plugs(prefs.getString("plugs", null)).firstOrNull()
        if (plug?.plug != first) plug = first?.let { PlugSwitch(it) { if (bound) render() } }
        val day = Workout.book(this).days.getOrNull(Workout.next(this))?.name
        pad = Pad(if (day == null) "Додай свій список" else (if (Workout.active(this)) "Триває: " else "Далі: ") + day,
            music = packageManager.getLaunchIntentForPackage(LivePolicy.YTM) != null)
        plug?.read()
        render()
    }

    private fun leave(intent: Intent) {
        pinned = null
        panel.collapse()
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun clearPanel() {
        if (leaving === panel) finishLeaving()
        if (!panelAttached) return
        panelAttached = false
        panel.animate().cancel()
        panel.clear()
        wm.removeViewImmediate(panel)
    }

    private fun finishLeaving() {
        val old = leaving ?: return
        leaving = null
        handler.removeCallbacks(dropLeaving)
        if (old === panel) panel.clear() else view.clear()
        val lp = if (old === panel) panelParams else params
        lp.flags = lp.flags and LP.FLAG_NOT_TOUCHABLE.inv()
        wm.removeViewImmediate(old)
    }

    /** Returns the first opacity of the capsule that replaces [old], or null with nothing left below it. */
    private fun retire(old: View): Float? {
        val music = old === view
        if (!(if (music) attached else panelAttached)) return null
        if (!ValueAnimator.areAnimatorsEnabled() || (if (music) exiting else panel.hidden && !panel.open)) {
            if (music) detach() else clearPanel()
            return null
        }
        // The replacement was itself on its way out, so it must not blink.
        val start = if (leaving != null) 1f else 0f
        finishLeaving()
        val open = cardOpen()
        old.animate().cancel()
        old.alpha = 1f
        old.scaleX = 1f
        old.scaleY = 1f
        val lp = if (music) params else panelParams
        lp.flags = lp.flags or LP.FLAG_NOT_TOUCHABLE
        if (music) attached = false else panelAttached = false
        leaving = old
        wm.updateViewLayout(old, lp)
        if (music) { view.cancelGestures(); view.expand(false) } else panel.leave()
        val ms = if (open) 460L else 300L
        handler.postDelayed(dropLeaving, (ms * ValueAnimator.getDurationScale()).toLong())
        return start
    }

    private fun render(rebind: Boolean = false) {
        handler.removeCallbacks(tick)
        if (!allowed()) {
            choices = emptyList()
            events.clear()
            message = null
            selected = ""
            pinned = null
            clearPanel()
            detach()
            finishLeaving()
            return
        }
        val now = SystemClock.elapsedRealtime()
        // A card the user opened stays until it is closed.
        if (panelAttached && panel.open) events[selected]?.let {
            events[selected] = it.first to maxOf(it.second, now + 4500L)
        }
        events.entries.removeAll { it.value.second <= now }
        if ("message" !in events) message = null
        val grid = gridItem()
        val gym = Workout.item(this)
        val clocks = Clocks.items(this)
        val done = clocks.any { it.finished }
        val justFinished = done && !completed
        if (justFinished) {
            pinned = null
            prioritizeFlash = false
        }
        completed = done
        val flashes = events.values.sortedByDescending { it.second }.map { it.first }
        // The rest between sets belongs to the workout card.
        val shown = clocks.filter { it.kind != "timer" || !Workout.resting(this) }
        choices = Activities.ordered(shown, flashes, controller != null, grid, gym) +
            Activities.quick(pad.copy(torch = if (torch.available) torch.lit else null,
                plug = plug?.run { if (busy) "…" else if (state == null) "Немає даних" else plug.name },
                plugOn = plug?.run { !busy && state?.on == true } == true))
        val nextTick = if (clocks.any { it.running }) 1000L
            else if (Grid.configured(this)) 30_000L else Long.MAX_VALUE
        // A stray swipe must not hide the real activity behind quick actions for long.
        if (pinned == "quick") {
            if (panelAttached && panel.open) quickUntil = now + 5000L
            else if (now >= quickUntil) pinned = null
        }
        val back = if (pinned == "quick") quickUntil - now else Long.MAX_VALUE
        val delay = minOf(nextTick, back, events.values.minOfOrNull { it.second - now } ?: Long.MAX_VALUE)
        if (delay != Long.MAX_VALUE) handler.postDelayed(tick, delay)
        if (choices.size == 1 || choices.none { it.kind == pinned }) pinned = null
        if (flashes.isEmpty()) prioritizeFlash = false
        val current = Activities.current(choices, flashes, prioritizeFlash, pinned)
        selected = current?.kind.orEmpty()
        if (choices.size == 1 && attached && controller == null) {
            // Let the music capsule finish its exit before the idle touch zone returns.
            selected = ""
            displayMusic(null)
            if (attached) return
            selected = "quick"
        }
        if (current == null || current.kind == "music") {
            val start = retire(panel)
            view.otherActivities = (choices.size - 2).coerceAtLeast(0)
            if (rebind || !attached || exiting || current == null) displayMusic(controller, start)
            return
        }
        val start = retire(view)
        if (leaving === panel) finishLeaving()
        panel.bind(current, if (current.kind == "quick") choices.size else choices.size - 1, start != null)
        if (!panelAttached) {
            sizePanel()
            val animate = ValueAnimator.areAnimatorsEnabled() && start != 1f
            panel.alpha = if (animate) 0f else 1f
            try {
                wm.addView(panel, panelParams)
                panelAttached = true
            } catch (_: WindowManager.BadTokenException) {
                panel.clear()
                return
            }
            if (animate) panel.animate().alpha(1f).setDuration(160L).start()
        }
        if (justFinished) panel.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }

    private fun cancelPresence() {
        transitionId++
        view.animate().cancel()
        exiting = false
        params.flags = params.flags and LP.FLAG_NOT_TOUCHABLE.inv()
    }

    private fun detach() {
        if (leaving === view) finishLeaving()
        if (!attached) return
        cancelPresence()
        view.clear()
        attached = false
        wm.removeViewImmediate(view)
    }

    private fun displayMusic(controller: MediaController?, start: Float? = null) {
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
                    .withEndAction { if (id == transitionId && exiting) { detach(); render() } }.start()
                return
            }
            OverlayChange.RESUME -> {
                cancelPresence()
                view.clear()
            }
            OverlayChange.ENTER -> {
                if (leaving === view) finishLeaving()
                view.alpha = if (animated) start ?: 0f else 1f
                view.scaleX = if (animated && start == null) .76f else 1f
                view.scaleY = view.scaleX
            }
        }
        view.bind(checkNotNull(controller))
        resizeMusic()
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

    private fun resizePanel() {
        if (!panelAttached && leaving !== panel) return
        val old = panelParams.width to panelParams.height
        sizePanel()
        if (old != panelParams.width to panelParams.height) wm.updateViewLayout(panel, panelParams)
    }

    private fun resizeMusic() {
        size(params, view.needsLargeWindow, 148, Player.DEPTH) { view.topBar = it }
        view.pivotX = params.width / 2f
        view.pivotY = view.topBar / 2f
        if (attached || leaving === view) wm.updateViewLayout(view,params)
    }

    private fun sizePanel() = size(panelParams, panel.needsLargeWindow, panel.compactWidth, panel.depth) { panel.topBar = it }

    private fun size(lp: LP, expanded: Boolean, compact: Int, depth: Float, setTop: (Int) -> Unit) {
        val metrics = wm.currentWindowMetrics
        val cut = metrics.windowInsets.displayCutout?.boundingRectTop
        val d = resources.displayMetrics.density
        val w = metrics.bounds.width()
        val lens = if(cut!=null && !cut.isEmpty) cut.centerY() else (24*d).toInt()
        val top = maxOf((48*d).toInt(), lens*2)
        setTop(top)
        lp.width = if (expanded) w-(24*d).toInt() else minOf((compact*d).toInt(), w/2)
        lp.height = top + if (expanded) (depth*PanelMotion.ROOM*d).toInt() else 0
    }

    override fun onConfigurationChanged(config:Configuration) {
        super.onConfigurationChanged(config)
        if(bound) { finishLeaving(); clearPanel(); music.stop(); sync() }
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { if(panelAttached) panel.collapse() else if(bound) view.expand(false) }
    private fun release() {
        if(!bound) return
        bound=false
        SessionAccess.refresh=null
        SetActivity.done=null
        SessionAccess.disconnected=null
        SessionAccess.posted=null
        SessionAccess.removed=null
        prefs.unregisterOnSharedPreferenceChangeListener(changes)
        connections.stop()
        torch.stop()
        unregisterReceiver(screen)
        music.stop()
    }
    override fun onUnbind(intent:Intent):Boolean { release(); return super.onUnbind(intent) }
    override fun onDestroy() { release(); super.onDestroy() }
}
