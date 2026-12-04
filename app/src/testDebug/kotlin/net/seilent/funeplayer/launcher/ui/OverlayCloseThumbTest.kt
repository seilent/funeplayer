package net.seilent.funeplayer.launcher.ui

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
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
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.scale
import net.seilent.funekit.api.Listing
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.npInline
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.queue.QueueGeo
import net.seilent.funekit.screens.music.queue.QueueModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class OverlayCloseThumbTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val context: Application = RuntimeEnvironment.getApplication()
    private val none = Insets(0, 0, 0, 0)
    private val a105 = Window(720, 1280, 35, none, none, none, none, none, Dpi(406.4f, 406.4f, 360, 720, 1280, 1, 720, 1280))
    private val home = scale(a105, Nav.None, Surface.Home)
    private val page: Scale = scale(a105, Nav.None, Surface.Page)
    private val holdMs = Tok.input_keyHoldMs.toLong()
    private lateinit var stack: PageStack<Screen>
    private lateinit var menu: Menu

    private val fake = frozenFake(FakeSet.Demo)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)

    private fun launcher() {
        installApps(context, APPS)
        val apps = Apps(context, Handler(Looper.getMainLooper()))
        npInline(rule.activity)
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(apps, { null }, home, page, 0, false, {}, music = suspend { music }, onMenu = { menu = it }) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }

    private fun apply() = rule.runOnUiThread { Snapshot.sendApplyNotifications() }

    private fun settle() {
        apply()
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        apply()
        rule.mainClock.advanceTimeByFrame()
        sync()
    }

    private fun sync() {
        repeat(SYNCS) {
            val d = rule.mainClock.currentTime - SystemClock.uptimeMillis()
            if (d > 0) ShadowSystemClock.advanceBy(Duration.ofMillis(d))
            if (d < 0) rule.mainClock.advanceTimeBy(-d, ignoreFrameDuration = true)
        }
        assertEquals(rule.mainClock.currentTime, SystemClock.uptimeMillis())
    }

    private fun frame() {
        apply()
        rule.mainClock.advanceTimeByFrame()
        sync()
    }

    private fun both(ms: Long) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
        rule.mainClock.advanceTimeBy(ms, ignoreFrameDuration = true)
        sync()
    }

    private fun queue(): QueueModel {
        val screen = Screen.Music(MusicEntry(stack.entry(), MusicPage.Queue))
        rule.runOnUiThread {
            stack.push(screen, MoveKind.T2)
            Snapshot.sendApplyNotifications()
        }
        settle()
        var frames = 0
        while (stack.phase != Phase.Rest) {
            rule.mainClock.advanceTimeByFrame()
            assertTrue(++frames < MAX_FRAMES)
        }
        settle()
        assertEquals(screen, stack.top)
        return ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[screen.entry] as QueueModel
    }

    @Test
    fun aRowMenuClosedOverTheQueueShowsItsFadedThumbAgain() {
        runBlocking { fake.player.play(Listing.Songs, fake.library.view().generation, 0, 0L) }
        launcher()
        val q = queue()
        both(HOLD + FADE + SETTLE)
        assertEquals("premise: the queue thumb has faded out", 0f, q.fade.at(SystemClock.uptimeMillis()), 0f)
        assertNotNull("premise: queue row $SONG_ROW has a menu target", q.target(SONG_ROW))
        val qg = QueueGeo(page)
        rule.onRoot().performTouchInput { down(Offset(page.widthPx / 2f, qg.top + SONG_ROW * qg.pitch - q.track.q + qg.pitch / 2f)) }
        apply()
        rule.mainClock.advanceTimeBy(holdMs, ignoreFrameDuration = true)
        sync()
        settle()
        rule.onRoot().performTouchInput { up() }
        settle()
        assertEquals("premise: the long press opened the row menu", OverKind.Sheet, stack.overlay?.kind)
        assertEquals("premise: the queue thumb stays faded under the open menu", 0f, q.fade.at(SystemClock.uptimeMillis()), 0f)
        assertTrue("premise: the scrim lies above the menu panel", menu.panelTop > 0)
        rule.onRoot().performTouchInput {
            down(Offset(page.widthPx / 2f, menu.panelTop / 2f))
            up()
        }
        var frames = 0
        while (stack.overlay != null) {
            frame()
            assertTrue("premise: the menu closes", ++frames < CLOSE_FRAMES)
        }
        frame()
        assertNull(stack.overlay)
        assertEquals("the queue thumb shows again at the menu close", 1f, q.fade.at(SystemClock.uptimeMillis()), 0f)
    }

    companion object {
        private const val APPS = 10
        private const val SETTLE = 1000L
        private const val MAX_FRAMES = 10
        private const val CLOSE_FRAMES = 120
        private const val SONG_ROW = 2
        private const val SYNCS = 4
        private val HOLD = Tok.scrollbar_hold.toLong()
        private val FADE = Tok.scrollbar_fade.toLong()
    }
}
