package net.seilent.funeplayer.launcher.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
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
import net.seilent.funekit.kit.ThumbRect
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
import net.seilent.funekit.screens.music.hub.HUB_FOLDERS
import net.seilent.funekit.screens.music.hub.HubGeo
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funekit.screens.music.hub.hubThumbAt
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
class SheetThumbTest {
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

    private class Shot(val px: IntArray, val w: Int) {
        fun red(x: Int, y: Int): Int = (px[y * w + x] shr RED) and BYTE
    }

    private class Spot(val x: Int, val y: Int, val groundY: Int)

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

    private fun now(): Long = SystemClock.uptimeMillis()

    private fun sync() {
        repeat(SYNCS) {
            val d = rule.mainClock.currentTime - SystemClock.uptimeMillis()
            if (d > 0) ShadowSystemClock.advanceBy(Duration.ofMillis(d))
            if (d < 0) rule.mainClock.advanceTimeBy(-d, ignoreFrameDuration = true)
        }
        assertEquals(rule.mainClock.currentTime, SystemClock.uptimeMillis())
    }

    private fun settle() {
        apply()
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        apply()
        rule.mainClock.advanceTimeByFrame()
        sync()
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
        frame()
    }

    private fun shot(): Shot {
        apply()
        val v = rule.activity.findViewById<View>(android.R.id.content)
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(Canvas(b)) }
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return Shot(px, b.width)
    }

    private fun push(screen: Screen.Music) {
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
    }

    private fun queue(): QueueModel {
        runBlocking { fake.player.play(Listing.Songs, fake.library.view().generation, 0, 0L) }
        launcher()
        val screen = Screen.Music(MusicEntry(stack.entry(), MusicPage.Queue))
        push(screen)
        return ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[screen.entry] as QueueModel
    }

    private fun hub(pivot: Int): HubModel {
        launcher()
        val screen = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        push(screen)
        val m = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[screen.entry] as HubModel
        rule.runOnUiThread { m.select(pivot) }
        settle()
        assertEquals(pivot, m.pivot)
        return m
    }

    private fun spot(bar: ThumbRect): Spot = Spot((bar.x0 + bar.x1) / HALF, (bar.y0 + bar.y1) / HALF, bar.y1 + GROUND_GAP)

    private fun topSpot(bar: ThumbRect): Spot = Spot((bar.x0 + bar.x1) / HALF, bar.y0 + TOP_IN, bar.y0 - GROUND_GAP)

    private fun show(fade: () -> Unit): Long {
        val t0 = now()
        rule.runOnUiThread { fade() }
        frame()
        return t0
    }

    private fun longPress(y: Float, t0: Long) {
        both(t0 + OPEN_INTO - holdMs - now())
        rule.onRoot().performTouchInput { down(Offset(page.widthPx / HALF.toFloat(), y)) }
        apply()
        rule.mainClock.advanceTimeBy(holdMs, ignoreFrameDuration = true)
        sync()
        frame()
        rule.onRoot().performTouchInput { up() }
        var frames = 0
        while (stack.overlay?.moving(now()) != false) {
            frame()
            assertTrue("premise: the row sheet opens and rises", ++frames < CLOSE_FRAMES)
        }
        assertEquals("premise: the long press opened the row sheet", OverKind.Sheet, stack.overlay?.kind)
    }

    private fun inked(s: Shot, p: Spot): Boolean = s.red(p.x, p.y) > s.red(p.x, p.groundY) + SLACK

    private fun holds(t0: Long, fade: () -> Float, p: Spot): Int {
        assertTrue("premise: the thumb point and its ground lie above the sheet panel", maxOf(p.y, p.groundY) < menu.panelTop)
        val held = shot()
        assertTrue("premise: the thumb is inked under the open sheet", inked(held, p))
        both(t0 + OPEN_INTO + HOLD_ON - now())
        assertEquals("premise: the live thumb has faded out", 0f, fade(), 0f)
        val later = shot()
        assertEquals("the thumb under the sheet holds its value at the open", held.red(p.x, p.y), later.red(p.x, p.y))
        return held.red(p.x, p.y)
    }

    @Test
    fun aRowSheetOverTheQueueHoldsTheQueueThumb() {
        val q = queue()
        val qg = QueueGeo(page)
        val bar = thumb(qg.thumb(q.size, q.track.q))
        val p = spot(bar)
        val t0 = show {
            q.fade.show(now())
            q.poke()
        }
        assertTrue("premise: the queue thumb is shown", inked(shot(), p))
        longPress(qg.top + SONG_ROW * qg.pitch - q.track.q + qg.pitch / HALF.toFloat(), t0)
        holds(t0, { q.fade.at(now()) }, p)
    }

    @Test
    fun aRowSheetOverTheHubHoldsTheHubThumb() {
        val m = hub(HUB_FOLDERS)
        val g = HubGeo(page)
        val bar = thumb(hubThumbAt(m, g, m.pivot, m.pane.track.q))
        val p = topSpot(bar)
        val t0 = show {
            m.fade.show(now())
            m.poke()
        }
        assertTrue("premise: the hub thumb is shown", inked(shot(), p))
        val pitch = g.pitch(HUB_FOLDERS)
        val row = (0 until FOLDER_ROWS).first { m.target(HUB_FOLDERS, it, 0) != null }
        longPress(g.top + row * pitch - m.pane.track.q + pitch / HALF.toFloat(), t0)
        holds(t0, { m.fade.at(now()) }, p)
    }

    @Test
    fun theFirstFrameAfterTheSheetGoesDrawsTheShownThumb() {
        val q = queue()
        val qg = QueueGeo(page)
        val bar = thumb(qg.thumb(q.size, q.track.q))
        val p = spot(bar)
        val t0 = show {
            q.fade.show(now())
            q.poke()
        }
        val full = shot()
        assertTrue("premise: the queue thumb is shown", inked(full, p))
        longPress(qg.top + SONG_ROW * qg.pitch - q.track.q + qg.pitch / HALF.toFloat(), t0)
        val held = holds(t0, { q.fade.at(now()) }, p)
        rule.onRoot().performTouchInput {
            down(Offset(page.widthPx / HALF.toFloat(), menu.panelTop / HALF.toFloat()))
            up()
        }
        var frames = 0
        while (stack.overlay != null) {
            frame()
            assertTrue("premise: the sheet closes", ++frames < CLOSE_FRAMES)
            if (stack.overlay != null) assertTrue("frame $frames of the close: the thumb is not below its held value", shot().red(p.x, p.y) >= held)
        }
        assertNull(stack.overlay)
        val first = shot()
        assertTrue("the first frame drawn with no overlay inks the thumb", inked(first, p))
        assertEquals("the first frame drawn with no overlay draws the full thumb", full.red(p.x, p.y).toFloat(), first.red(p.x, p.y).toFloat(), 1f)
    }

    private fun thumb(r: ThumbRect?): ThumbRect {
        assertNotNull("premise: the page has a thumb", r)
        return requireNotNull(r)
    }

    companion object {
        private const val APPS = 10
        private const val SETTLE = 1000L
        private const val MAX_FRAMES = 10
        private const val CLOSE_FRAMES = 120
        private const val SONG_ROW = 2
        private const val FOLDER_ROWS = 6
        private const val TOP_IN = 4
        private const val SYNCS = 4
        private const val HALF = 2
        private const val GROUND_GAP = 10
        private const val SLACK = 4
        private const val RED = 16
        private const val BYTE = 0xFF
        private const val OPEN_INTO = 1100L
        private const val HOLD_ON = 1500L
    }
}
