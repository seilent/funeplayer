package net.seilent.funeplayer.nowplaying

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.seilent.funeplayer.open

object NowPlaying {
    private class Tracked(val controller: MediaController, val callback: MediaController.Callback) {
        private var meta: MediaMetadata? = controller.metadata
        private var playback: PlaybackState? = controller.playbackState
        private var art: Art? = Playing.artOf(null, meta)
        var playing = build()
            private set

        fun meta(m: MediaMetadata?) {
            meta = m
            art = Playing.artOf(art, m)
            playing = build()
        }

        fun playback(s: PlaybackState?) {
            playback = s
            playing = build()
        }

        private fun build() = Playing.of(controller.packageName, controller.sessionToken, meta, playback, art)
    }

    private val flow = MutableStateFlow<List<Playing>>(emptyList())
    val sessions: StateFlow<List<Playing>> = flow.asStateFlow()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var manager: MediaSessionManager? = null
    private val tracked = HashMap<MediaSession.Token, Tracked>()
    private var order = emptyList<MediaSession.Token>()
    private val changed = MediaSessionManager.OnActiveSessionsChangedListener { track(it.orEmpty()) }

    fun component(context: Context) = ComponentName(context, Listener::class.java)

    fun granted(context: Context) = context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component(context))

    fun accessIntent(context: Context): Intent = if (Build.VERSION.SDK_INT >= 30) {
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component(context).flattenToString())
    } else {
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    }

    fun openAccess(context: Context) = context.open(accessIntent(context)) || context.open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))

    fun start(context: Context) {
        val app = context.applicationContext
        if (manager != null || !granted(app)) return
        val m = app.getSystemService(MediaSessionManager::class.java)
        val c = component(app)
        try {
            m.addOnActiveSessionsChangedListener(changed, c, main)
            manager = m
            track(m.getActiveSessions(c))
        } catch (e: SecurityException) {
            stop()
        }
    }

    fun stop() {
        manager?.removeOnActiveSessionsChangedListener(changed)
        manager = null
        track(emptyList())
    }

    fun play(p: Playing) {
        controls(p)?.play()
    }

    fun pause(p: Playing) {
        controls(p)?.pause()
    }

    fun toggle(p: Playing) = if (p.playing) pause(p) else play(p)

    fun next(p: Playing) {
        controls(p)?.skipToNext()
    }

    fun previous(p: Playing) {
        controls(p)?.skipToPrevious()
    }

    fun seek(p: Playing, ms: Long) {
        controls(p)?.seekTo(ms)
    }

    private fun controls(p: Playing) = p.token?.let { tracked[it]?.controller?.transportControls }

    private fun track(controllers: List<MediaController>) {
        val keep = controllers.map { it.sessionToken }
        for (t in tracked.keys - keep.toSet()) untrack(t)
        for (c in controllers) {
            val t = c.sessionToken
            if (t in tracked) continue
            val cb = object : MediaController.Callback() {
                override fun onMetadataChanged(metadata: MediaMetadata?) {
                    tracked[t]?.meta(metadata)
                    publish()
                }

                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    tracked[t]?.playback(state)
                    publish()
                }

                override fun onSessionDestroyed() {
                    untrack(t)
                    publish()
                }
            }
            tracked[t] = Tracked(c, cb)
            c.registerCallback(cb, main)
        }
        order = keep
        publish()
    }

    private fun untrack(t: MediaSession.Token) {
        tracked.remove(t)?.let { it.controller.unregisterCallback(it.callback) }
    }

    private fun publish() {
        flow.value = order.mapNotNull { tracked[it]?.playing }
    }
}
