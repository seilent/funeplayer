package net.seilent.funeplayer.launcher.ui

import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.Dpi
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Menu
import net.seilent.funekit.kit.RowKind
import net.seilent.funekit.kit.StatusState
import net.seilent.funekit.kit.Toast
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.np.NpLayout
import net.seilent.funekit.kit.overlay.VolumeHud
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.quickplay.QuickplayState
import net.seilent.funekit.kit.stack.InputGate
import net.seilent.funekit.kit.stack.MovePaint
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.scale
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.Lyrics
import net.seilent.funekit.api.Player
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.client.Photos
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.npInline
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funekit.screens.host.IdleClock
import net.seilent.funekit.screens.host.QpSource
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.hub.HUB_SONGS
import net.seilent.funekit.screens.music.hub.HubGeo
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funekit.screens.music.hub.rowModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import kotlin.math.roundToInt

abstract class VolumeRig {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val a105 = Window(720, 1280, 35, none, none, none, none, none, Dpi(406.4f, 406.4f, 360, 720, 1280, 1, 720, 1280))
    protected val home: Scale = scale(a105, Nav.None, Surface.Home)
    protected val page: Scale = scale(a105, Nav.None, Surface.Page)
    protected val np: Scale = scale(a105, Nav.None, Surface.NowPlaying)
    protected val shorter: Scale = scale(Window(720, 1080, 35, none, none, none, none, none), Nav.None, Surface.NowPlaying)
    protected var npNow by mutableStateOf(np)
    protected val geo = HubGeo(page)
    protected val gate = InputGate()
    protected val keys = VolumeKeys()
    protected lateinit var stack: PageStack<Screen>

    protected open val set: FakeSet get() = FakeSet.Demo
    protected val fake = frozenFake(set)
    protected var reply: CompletableDeferred<Unit>? = null
    protected lateinit var volHud: VolumeHud
    protected lateinit var toastOf: Toast

    private val player = object : Player by fake.player {
        override suspend fun play(listing: Listing, generation: Long, index: Int, posMs: Long, shuffle: Boolean) {
            reply?.await()
            fake.player.play(listing, generation, index, posMs, shuffle)
        }
    }

    protected open val lyrics: Lyrics get() = fake.lyrics

    protected val music by lazy { MusicSource(fake.library, player, fake.quickplay, fake.favorites, fake.playlists, lyrics, fake.settings) }

    protected fun launcher(
        apps: Int = 0,
        onMove: (MovePaint) -> Unit = {},
        onQuickplay: (QuickplayState) -> Unit = {},
        idle: IdleClock? = null,
        onMenu: (Menu) -> Unit = {},
        onStatus: (StatusState) -> Unit = {},
        qp: QpSource? = null,
        cover: Boolean = false,
        saverKeys: SaverKeys? = null,
        photos: (suspend () -> Photos)? = null,
    ) {
        val context = rule.activity.application
        val list = if (apps > 0) {
            installApps(context, apps)
            Apps(context, Handler(Looper.getMainLooper()))
        } else {
            null
        }
        npInline(rule.activity)
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(list, { qp }, home, page, 0, false, {}, music = suspend { music }, photos = photos, npScale = npNow, gate = gate, volumeKeys = keys, onMove = onMove, onQuickplay = onQuickplay, onVolume = { volHud = it }, onToast = { toastOf = it }, onMenu = onMenu, idle = idle, saverKeys = saverKeys, onStatus = onStatus, cover = cover) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        settle()
    }

    protected fun apply() = rule.runOnUiThread { Snapshot.sendApplyNotifications() }

    protected fun sync() {
        if (rule.mainClock.currentTime < SystemClock.uptimeMillis()) rule.mainClock.advanceTimeBy(SystemClock.uptimeMillis() - rule.mainClock.currentTime)
        val d = rule.mainClock.currentTime - SystemClock.uptimeMillis()
        if (d > 0) ShadowSystemClock.advanceBy(Duration.ofMillis(d))
    }

    protected fun frame() {
        apply()
        rule.mainClock.advanceTimeByFrame()
        sync()
    }

    protected fun frames(ms: Long) {
        val end = rule.mainClock.currentTime + ms
        while (rule.mainClock.currentTime < end) frame()
    }

    protected fun until(what: String, ok: () -> Boolean) {
        var n = 0
        while (!ok()) {
            frame()
            assertTrue(what, ++n < MAX_FRAMES)
        }
    }

    protected fun settle() {
        apply()
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        apply()
        rule.mainClock.advanceTimeByFrame()
        sync()
    }

    protected fun now(): Long = SystemClock.uptimeMillis()

    protected fun send(action: Int, x: Float, y: Float, down: Long) {
        val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).also { it.source = InputDevice.SOURCE_TOUCHSCREEN }
        gate.touch(e) { rule.activity.dispatchTouchEvent(it) }
        e.recycle()
    }

    protected fun tap(x: Float, y: Float) {
        sync()
        val d = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, x, y, d)
        ShadowSystemClock.advanceBy(Duration.ofMillis(TAP_MS))
        send(MotionEvent.ACTION_UP, x, y, d)
        apply()
    }

    protected fun key(code: Int, action: Int = KeyEvent.ACTION_DOWN): Boolean {
        var used = false
        rule.runOnUiThread { used = gate.key(KeyEvent(action, code)) { keys.key(it) } }
        apply()
        return used
    }

    protected fun press(code: Int = KeyEvent.KEYCODE_VOLUME_UP) {
        assertTrue("the volume key is consumed", key(code))
        key(code, KeyEvent.ACTION_UP)
    }

    private val audio: AudioManager get() = rule.activity.getSystemService(AudioManager::class.java)

    protected fun index(): Int = audio.getStreamVolume(AudioManager.STREAM_MUSIC)

    protected fun setIndex(i: Int) = audio.setStreamVolume(AudioManager.STREAM_MUSIC, i, 0)

    protected fun maxIndex(): Int = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    protected fun pct(i: Int = index()): Int = (100f * i / maxIndex()).roundToInt()

    protected fun hud(): VolumeHud? = stack.overlay?.takeIf { it.kind == OverKind.Volume }?.hud as? VolumeHud

    protected fun up(): Boolean = hud()?.visible(now()) == true

    protected fun hx(u: Float): Float = u * np.ppu + (np.left - page.left)

    protected fun hy(u: Float): Float = u * np.ppu

    protected val board get() = np.board

    protected fun songs(n: Int): List<Long> = runBlocking { fake.library.view().page(Listing.Songs, 0, n).rows.map { it.id } }

    protected fun playing(n: Int = 3, at: Int = 1): List<Long> {
        val ids = songs(n)
        runBlocking { fake.player.play(ids, at, 0) }
        settle()
        return ids
    }

    protected fun models() = ViewModelProvider(rule.activity)[LauncherModels::class.java]

    protected fun toNp() {
        rule.runOnUiThread {
            stack.push(Screen.Music(MusicEntry(stack.entry(), MusicPage.NowPlaying)), MoveKind.T7)
            Snapshot.sendApplyNotifications()
        }
        settle()
        until("premise: now playing lands") { stack.phase == Phase.Rest }
        settle()
        assertTrue("premise: now playing is the top", stack.top?.let(::isNp) == true)
    }

    protected fun artTap() {
        val g = NpLayout(np)
        tap(np.left - page.left + g.artX + g.artSide / 2f, g.artY + g.artSide / 2f)
    }

    protected fun hubSongs(): Pair<Screen.Music, HubModel> {
        val screen = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        rule.runOnUiThread {
            stack.push(screen, MoveKind.T2)
            Snapshot.sendApplyNotifications()
        }
        settle()
        until("premise: the hub push lands") { stack.phase == Phase.Rest }
        val m = models().pages[screen.entry] as HubModel
        rule.runOnUiThread {
            m.select(HUB_SONGS)
            Snapshot.sendApplyNotifications()
        }
        settle()
        settle()
        assertEquals(screen, stack.top)
        assertEquals("premise: songs row $ITEM_ROW is a song", RowKind.Item, m.rowModel(HUB_SONGS, ITEM_ROW)?.kind)
        return screen to m
    }

    protected fun goneAfter(): Long = Tok.motion_volumeOpenEnd.toLong() + Tok.motion_volumeRestHold.toLong() + Tok.motion_volumeRestSlow.toLong() + Tok.motion_volumeScrimOut.toLong()

    companion object {
        const val SETTLE = 1000L
        const val MAX_FRAMES = 400
        const val TAP_MS = 50L
        const val ITEM_ROW = 3
    }
}
