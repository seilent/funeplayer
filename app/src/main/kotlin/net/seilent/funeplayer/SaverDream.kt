package net.seilent.funeplayer

import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.service.dreams.DreamService
import android.util.Log
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.core.view.ViewCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Platform
import net.seilent.funekit.Surface
import net.seilent.funekit.kit.Accent
import net.seilent.funekit.kit.Play
import net.seilent.funekit.kit.hostGround
import net.seilent.funekit.navMode
import net.seilent.funekit.scale
import net.seilent.funekit.screens.host.playOf
import net.seilent.funekit.screens.host.rememberNpFeeds
import net.seilent.funekit.screens.music.nowplaying.NpFeed
import net.seilent.funekit.screens.saver.SaverScreen
import net.seilent.funeplayer.launcher.Prefs
import net.seilent.funeplayer.launcher.ui.BackdropInputs
import net.seilent.funeplayer.launcher.ui.artistBackdrop
import net.seilent.funeplayer.launcher.ui.barsSeen
import net.seilent.funeplayer.launcher.ui.laidNav
import net.seilent.funeplayer.launcher.ui.navHidden
import net.seilent.funeplayer.launcher.ui.noPhone
import net.seilent.funeplayer.launcher.ui.pageScaleKey
import net.seilent.funeplayer.launcher.ui.rowOn
import net.seilent.funeplayer.ui.settings.Look

private const val TAG = "fp-dream"

private fun dreamLog(line: String) {
    Log.w(TAG, line)
}

internal class DreamLife : LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = registry

    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

    fun created() {
        saved.performRestore(null)
        move(Lifecycle.State.CREATED)
    }

    fun attached(decor: View) {
        decor.setViewTreeLifecycleOwner(this)
        decor.setViewTreeSavedStateRegistryOwner(this)
        if (!registry.currentState.isAtLeast(Lifecycle.State.STARTED)) move(Lifecycle.State.STARTED)
    }

    fun dreaming() = move(Lifecycle.State.RESUMED)

    fun stopped() = move(Lifecycle.State.CREATED)

    fun ended() = move(Lifecycle.State.DESTROYED)

    private fun move(s: Lifecycle.State) {
        if (registry.currentState != Lifecycle.State.DESTROYED) registry.currentState = s
    }
}

class SaverDream : DreamService() {
    private val life = DreamLife()
    private val now: () -> Long = { SystemClock.uptimeMillis() }
    private var since = 0L
    private var linked = false
    private var shown by mutableStateOf(false)
    private var dreaming = false
    private var done = false
    @Suppress("DEPRECATION")
    private val lock by lazy { getSystemService(PowerManager::class.java).newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "funeplayer:dream").apply { setReferenceCounted(false) } }

    override fun onCreate() {
        super.onCreate()
        isScreenBright = false
        life.created()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        Platform.edgeToEdge(window)
        isFullscreen = true
        Platform.systemBars(window, false)
        life.attached(window.decorView)
        since = now()
        setContentView(ComposeView(this).apply { setContent { Dream() } })
    }

    override fun onWindowAttributesChanged(attrs: WindowManager.LayoutParams) {
        super.onWindowAttributesChanged(attrs)
        val w = window ?: return
        val d = w.peekDecorView() ?: return
        if (d.parent != null) w.windowManager.updateViewLayout(d, attrs)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) Platform.systemBars(window, false)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        life.dreaming()
        dreaming = true
        bright()
    }

    override fun onDreamingStopped() {
        dreamLog(if (linked) "dream: stopped" else "dream: stopped, no link after ${now() - since} ms")
        dreaming = false
        lock.release()
        life.stopped()
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        lock.release()
        life.ended()
        super.onDetachedFromWindow()
    }

    override fun onDestroy() {
        lock.release()
        life.ended()
        super.onDestroy()
    }

    private fun answered(play: Play) {
        if (done) return
        val first = !linked
        linked = true
        when {
            play == Play.Playing && !shown -> {
                shown = true
                dreamLog("dream: shown ${now() - since} ms")
                bright()
            }
            play == Play.Playing -> Unit
            first -> {
                dreamLog("dream: nothing playing")
                end()
            }
            else -> end()
        }
    }

    private fun bright() {
        if (shown && dreaming && !done) lock.acquire()
    }

    private fun end() {
        done = true
        lock.release()
        finish()
    }

    @Composable
    private fun Dream() {
        val view = LocalView.current
        val config = LocalConfiguration.current
        val density = LocalDensity.current
        val bars = barsSeen(density)
        val insets = ViewCompat.getRootWindowInsets(view)
        if (insets == null) {
            Box(Modifier.fillMaxSize().hostGround())
            return
        }
        val look = remember { Look.of(Prefs.of(this).values.value) }
        @Suppress("DEPRECATION")
        val dpi = remember(config) { Platform.dpi(window.windowManager.defaultDisplay) }
        val w = Platform.window(window, insets, dpi)
        val raw = navMode(w)
        val nav = laidNav(raw, navHidden(rowOn(look.navBar, raw), false))
        val s = remember(pageScaleKey(w, nav, bars, config.screenWidthDp, config.screenHeightDp, dpi)) { scale(w, nav, Surface.NowPlaying) }
        val scope = rememberCoroutineScope()
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val music = remember { PlayerLink.music(this) }
        val photos = remember { PlayerLink.of(this).photos }
        val inputs = remember { MutableStateFlow(BackdropInputs(null, null, 0, 0, false)) }
        val artist = remember(lifecycle) { artistBackdrop(lifecycle, scope, inputs, ::dreamLog) }
        SideEffect { inputs.value = BackdropInputs(photos, music.player.state, s.widthPx, s.heightPx, false) }
        val track by remember(music, scope) { music.player.state.map { it.track }.stateIn(scope, SharingStarted.Eagerly, music.player.state.value.track) }.collectAsState()
        val feeds = rememberNpFeeds(music, noPhone, artist.picture, s, Dispatchers.Default, ::dreamLog, now, look.saverLyrics, cover = { !artist.wanted(track) })
        val generation by music.library.generation.collectAsState()
        val feed = feeds.feed
        val ready = generation > 0 || (feed as? NpFeed.Own)?.state?.track != null
        val play = playOf(feed)
        LaunchedEffect(ready, play) {
            if (ready) answered(play)
        }
        if (!shown) {
            Box(Modifier.fillMaxSize().hostGround())
            return
        }
        FuneTheme(s) {
            SaverScreen(feeds, Accent.color(look.accentHue, look.accentOff), look.accentOff, look.saverBlur, look.saverLyrics, { null }, window, now, ::dreamLog) { _, p -> artist.current(p) }
        }
    }
}
