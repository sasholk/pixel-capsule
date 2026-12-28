package dev.pixel.capsule

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService

// No notification callbacks. The user grants this component access to active media sessions.
class SessionAccess : NotificationListenerService() {
    override fun onListenerConnected() { refresh?.invoke() }
    override fun onListenerDisconnected() { refresh?.invoke() }
    companion object { var refresh: (() -> Unit)? = null }
}

val PlaybackState?.playing: Boolean get() = this?.state == PlaybackState.STATE_PLAYING

class Music(context: Context, val emit: (MediaController?) -> Unit) {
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

    private fun render() {
        if (!active) return
        emit(LivePolicy.choose(watched, { it.packageName }) {
            when (it.playbackState?.state) {
                PlaybackState.STATE_PLAYING -> 3
                PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING -> 2
                PlaybackState.STATE_PAUSED -> 1
                else -> 0
            }
        })
    }

    private fun reload() {
        if (!active) return
        try {
            watched.forEach { it.unregisterCallback(callback) }
            watched = manager!!.getActiveSessions(access).filter { it.packageName == LivePolicy.YTM }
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
            } catch (_: SecurityException) { emit(null); return }
        }
        reload()
    }

    fun stop() {
        if (active) {
            active = false
            runCatching { manager?.removeOnActiveSessionsChangedListener(listener) }
            watched.forEach { it.unregisterCallback(callback) }
            watched = emptyList()
        }
        emit(null)
    }
}
