package dev.pixel.capsule

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

// Media sessions, plus Telegram messages when the user turns them on. Everything else is dropped.
class SessionAccess : NotificationListenerService() {
    override fun onListenerConnected() { refresh?.invoke() }
    override fun onListenerDisconnected() { disconnected?.invoke() }
    override fun onNotificationPosted(sbn: StatusBarNotification, rankings: RankingMap) {
        val show = posted ?: return
        val rank = Ranking()
        if (rankings.getRanking(sbn.key, rank) && (!rank.matchesInterruptionFilter() ||
                rank.importance < NotificationManager.IMPORTANCE_DEFAULT)) return
        if (prefs.getBoolean("telegram", false)) Messages.read(sbn)?.takeIf { Messages.fresh(it) }?.let(show)
    }
    override fun onNotificationRemoved(sbn: StatusBarNotification) { removed?.invoke(sbn.key) }
    companion object {
        var refresh: (() -> Unit)? = null
        var disconnected: (() -> Unit)? = null
        var posted: ((Message) -> Unit)? = null
        var removed: ((String) -> Unit)? = null
    }
}

val PlaybackState?.playing: Boolean get() = this?.state == PlaybackState.STATE_PLAYING

class Music(context: Context, private val emit: (MediaController?) -> Unit, private val remove: () -> Unit) {
    // Only same-process instrumentation in a debuggable APK can opt into a local fixture.
    companion object {
        @Volatile internal var allowTestSession = false
        @Volatile internal var pauseLinger = 5 * 60_000L
    }
    private val self = context.packageName
    private val debuggable = context.applicationInfo.flags and
        android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0

    private fun source(controller: MediaController): String {
        val name = controller.packageName
        return if (debuggable && allowTestSession && name == self) LivePolicy.YTM else name
    }

    private val manager = context.getSystemService(MediaSessionManager::class.java)
    private val access = ComponentName(context, SessionAccess::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var watched = listOf<MediaController>()
    private var active = false
    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: android.media.MediaMetadata?) = render()
        override fun onPlaybackStateChanged(state: PlaybackState?) = render()
        override fun onSessionDestroyed() = reload()
    }
    private val listener = MediaSessionManager.OnActiveSessionsChangedListener { if (active) reload() }

    private var displayed: android.media.session.MediaSession.Token? = null
    private var waiting = false
    private val expireTransition: Runnable = Runnable {
        waiting = false
        // A slow connection must not close the player that is being looked at.
        if (!holding()) displayed = null
        render()
    }

    // Survives stop(), so closing the shade or unlocking brings a recently paused player back.
    private var last: android.media.session.MediaSession.Token? = null
    private var pausedAt = 0L
    var holding: () -> Boolean = { false }
    private val expirePause = Runnable { render() }

    private fun paused(): MediaController? {
        val controller = watched.firstOrNull { it.sessionToken == last } ?: return null
        val state = controller.playbackState
        if (state?.state != PlaybackState.STATE_PAUSED) return null
        val now = SystemClock.elapsedRealtime()
        if (pausedAt == 0L) pausedAt = state.lastPositionUpdateTime.takeIf { it in 1..now } ?: now
        val left = pausedAt + pauseLinger - now
        val held = holding()
        if (left <= 0 && !held) return null
        handler.postDelayed(expirePause, if (held) maxOf(left, 5000L) else left)
        return controller
    }

    fun dismissPaused() {
        last = null
        render()
    }

    private fun cancelTransition() {
        if (waiting) handler.removeCallbacks(expireTransition)
        waiting = false
    }

    private fun render() {
        if (!active) return
        // Keep paused controllers subscribed so playback can resume without a session change.
        handler.removeCallbacks(expirePause)
        val playing = LivePolicy.choose(watched, ::source) { it.playbackState.playing }
        if (playing != null) {
            last = playing.sessionToken
            pausedAt = 0L
        }
        val next = playing ?: paused()
        if (next == null && displayed != null) {
            val current = watched.firstOrNull { it.sessionToken == displayed }
            when (current?.playbackState?.state) {
                PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING,
                PlaybackState.STATE_SKIPPING_TO_NEXT, PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
                PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM -> {
                    // Keep the last rendered frame only for this session. Metadata bursts
                    // must not extend the grace period.
                    if (!waiting) {
                        waiting = true
                        handler.postDelayed(expireTransition, 1500L)
                    }
                    return
                }
            }
        }
        cancelTransition()
        displayed = next?.sessionToken
        emit(next)
    }

    private fun reload() {
        if (!active) return
        try {
            watched.forEach { it.unregisterCallback(callback) }
            watched = manager!!.getActiveSessions(access).filter { source(it) == LivePolicy.YTM }
            watched.forEach { it.registerCallback(callback, handler) }
            render()
        } catch (_: SecurityException) { stop() }
    }

    fun start() {
        if (manager == null) return
        if (!active) {
            try {
                manager.addOnActiveSessionsChangedListener(listener, access, handler)
                active = true
            } catch (_: SecurityException) { remove(); return }
        }
        reload()
    }

    fun stop() {
        cancelTransition()
        handler.removeCallbacks(expirePause)
        displayed = null
        if (active) {
            active = false
            runCatching { manager?.removeOnActiveSessionsChangedListener(listener) }
            watched.forEach { it.unregisterCallback(callback) }
            watched = emptyList()
        }
        remove()
    }
}
