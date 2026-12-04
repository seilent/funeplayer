package net.seilent.funeplayer.launcher.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Chrome
import net.seilent.funekit.kit.ThumbRect
import net.seilent.funekit.kit.Word
import net.seilent.funekit.kit.listThumbOf
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.motion.Part
import net.seilent.funekit.kit.motion.Prop
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.hub.HubGeo
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funekit.screens.music.hub.hubThumbAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-440dpi")
class DrawerThumbTest {
    private val rig = CoastRig(apps = APPS)

    @get:Rule
    val rule = rig.rule

    private val bar: ThumbRect by lazy { requireNotNull(listThumbOf(rig.page, rig.geo.top, rig.geo.bottom, rig.rows.size, rig.geo.pitch, 0L)) }
    private val cx: Int get() = (bar.x0 + bar.x1) / HALF
    private val cy: Int get() = (bar.y0 + bar.y1) / HALF
    private val groundY: Int get() = bar.y1 + (rig.geo.bottom - bar.y1) / HALF

    private class Shot(val px: IntArray, val w: Int, val h: Int) {
        fun at(x: Int, y: Int): Int = px[y * w + x]

        fun alpha(x: Int, y: Int): Int = at(x, y) ushr ALPHA
    }

    private fun shot(): Shot {
        rig.apply()
        val v = rule.activity.findViewById<View>(android.R.id.content)
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(Canvas(b)) }
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return Shot(px, b.width, b.height)
    }

    private fun inked(s: Shot): Boolean = s.alpha(cx, cy) > s.alpha(cx, groundY) + SLACK

    private fun count(s: Shot, x0: Int, x1: Int, y0: Int, y1: Int): Int {
        val ground = s.alpha(cx, groundY)
        var n = 0
        for (py in y0 until minOf(y1, s.h)) for (px in x0 until minOf(x1, s.w)) if (s.alpha(px, py) > ground + SLACK) n++
        return n
    }

    private fun ink(s: Shot): Int = count(s, rig.page.widthPx * RIGHT / TENTHS, rig.page.widthPx, rig.geo.top, rig.geo.bottom)

    private fun rowInk(s: Shot): Int = count(s, 0, rig.page.widthPx * RIGHT / TENTHS, rig.geo.top + rig.geo.pitch, rig.geo.top + 2 * rig.geo.pitch)

    private fun landed(): Shot {
        val s = shot()
        assertEquals("the ground under the thumb is undrawn", 0, s.alpha(cx, groundY))
        assertTrue("the readback sees the first app row drawn in the same pass", rowInk(s) > 0)
        return s
    }

    private fun advanceTo(t: Long) {
        if (t > rig.now) rule.mainClock.advanceTimeBy(t - rig.now, ignoreFrameDuration = true)
        rig.apply()
    }

    private fun onScreen(): Boolean = bar.x0 + Math.round(rig.stack.move.at(Part.Content, Prop.X, rig.now)) < rig.page.widthPx

    private fun swapFrame(moveInk: MutableList<Int>? = null, rowsInk: MutableList<Int>? = null): Long {
        var frames = 0
        var w = -1L
        while (true) {
            rig.frame()
            if (w < 0 && rig.stack.phase == Phase.Enter) w = rig.now
            if (w >= 0 && rig.stack.phase == Phase.Rest) return w
            if (moveInk != null && rig.stack.phase == Phase.Enter && rig.now >= rig.stack.move.swapAt + SLID && onScreen()) {
                val s = shot()
                moveInk += ink(s)
                rowsInk?.add(count(s, 0, rig.page.widthPx * RIGHT / TENTHS, rig.geo.top, rig.geo.bottom))
            }
            assertTrue(++frames < MOVE_FRAMES)
        }
    }

    private fun swipeOpen(moveInk: MutableList<Int>? = null): Long {
        rule.runOnUiThread { rig.open(false) }
        rig.apply()
        val w = swapFrame(moveInk)
        assertEquals(Screen.Drawer, rig.stack.top)
        return w
    }

    private fun rest() {
        var frames = 0
        while (rig.stack.phase != Phase.Rest) {
            rig.frame()
            assertTrue(++frames < MOVE_FRAMES)
        }
        rig.frame()
    }

    private fun close() {
        rig.back()
        var frames = 0
        while (rig.stack.top != null || rig.stack.phase != Phase.Rest) {
            rig.frame()
            assertTrue(++frames < MOVE_FRAMES)
        }
        rig.frame()
    }

    @Test
    fun aFirstSwipeOpenLandsWithTheThumbAndFadesItOut() {
        rig.launcher()
        val moveInk = mutableListOf<Int>()
        val w = swipeOpen(moveInk)
        assertTrue("the frozen thumb shows in the slide layer: $moveInk", moveInk.any { it > 0 })
        assertTrue("drawn at the land", inked(landed()))
        advanceTo(w + HOLD - FRAME)
        assertTrue("drawn on the last frame before the hold end", inked(shot()))
        advanceTo(w + HOLD + FADE + FRAME)
        rig.frame()
        rig.frame()
        assertTrue(rig.now >= w + HOLD + FADE)
        assertFalse("gone after the fade", inked(shot()))
    }

    @Test
    fun aReopenAfterTheFadeShowsTheThumbFromTheSwap() {
        rig.launcher()
        swipeOpen()
        val first = landed()
        assertTrue("drawn at the first land", inked(first))
        val full = first.at(cx, cy)
        close()
        advanceTo(rig.now + REOPEN)
        rule.runOnUiThread { rig.open(false) }
        rig.apply()
        var frames = 0
        while (rig.stack.turn == null) {
            rig.frame()
            assertTrue(++frames < MOVE_FRAMES)
        }
        val t0 = requireNotNull(rig.stack.turn).at
        assertEquals(0f, rig.state.fade.at(t0), 0f)
        val moveInk = mutableListOf<Int>()
        val rowsInk = mutableListOf<Int>()
        val w = swapFrame(moveInk, rowsInk)
        assertTrue(moveInk.isNotEmpty())
        assertTrue("the move readback sees the arriving rows: $rowsInk", rowsInk.all { it > 0 })
        assertTrue("the thumb shows in the move canvas from the swap: $moveInk", moveInk.all { it > 0 })
        assertEquals("full at the land", full, landed().at(cx, cy))
        advanceTo(w + HOLD + FADE + FRAME)
        rig.frame()
        rig.frame()
        assertFalse("gone after the fade", inked(shot()))
    }

    @Test
    fun theLastT2wFrameIsTheDrawerAtRest() {
        rig.launcher()
        rule.runOnUiThread { rig.open(false) }
        rig.apply()
        var last: Shot? = null
        var frames = 0
        while (rig.stack.top == null || rig.stack.phase != Phase.Rest) {
            rig.frame()
            if (rig.stack.phase == Phase.Enter) {
                assertEquals(MoveKind.T2w, rig.stack.move.kind)
                if (rig.now - rig.stack.move.t0 >= LAST_MOVE) last = shot()
            }
            assertTrue(++frames < MOVE_FRAMES)
        }
        val moved = requireNotNull(last)
        val rest = landed()
        var worst = 0
        for (i in rest.px.indices) {
            for (c in 0 until ARGB) {
                val sh = c * BYTE
                worst = maxOf(worst, abs(((rest.px[i] ushr sh) and LEVELS) - ((moved.px[i] ushr sh) and LEVELS)))
            }
        }
        assertTrue("the last move frame against the first rest frame, worst $worst levels", worst <= 1)
    }

    @Test
    fun theFrameLoopGoesIdleAtHomeAfterACloseWithinTheHold() {
        rig.launcher()
        val w = swipeOpen()
        assertTrue(inked(landed()))
        advanceTo(w + CLOSE_AFTER)
        close()
        assertFalse(rig.state.composed)
        val d = Drawer(rig.page, Chrome(rig.page, Word.none, emptyList()), rig.state)
        assertFalse(d.animating(rig.now, 0))
        assertNull(d.wakeAt(rig.now))
        advanceTo(w + HOLD + FRAME)
        rig.frame()
        assertTrue("a fade no longer tracked reads as fading", rig.state.fade.fading(rig.now))
        assertFalse(d.animating(rig.now, 0))
        assertNull(d.wakeAt(rig.now))
        val before = rig.now
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertTrue("the frame loop went idle across the hold end: ${rig.now - before} ms of frames", rig.now - before <= IDLE_MS)
    }

    @Test
    fun theJumpGridClosingOverTheDrawerShowsTheDrawerThumbOnTheFirstFrameAfterItGoes() {
        rig.launcher()
        rig.openDrawer()
        rule.onRoot().performTouchInput {
            down(Offset(rig.page.widthPx / 2f, rig.geo.top + rig.geo.pitch / 2f))
            up()
        }
        rig.settle()
        assertEquals(OverKind.Jump, rig.stack.overlay?.kind)
        advanceTo(rig.now + HOLD + FADE + FRAME)
        rig.frame()
        assertEquals("the drawer thumb has faded under the grid", 0f, rig.state.fade.at(rig.now), 0f)
        rig.syncClock()
        rule.runOnUiThread { rig.stack.close() }
        rig.apply()
        var frames = 0
        while (rig.stack.overlay != null) {
            rig.frame()
            assertTrue(++frames < MOVE_FRAMES)
        }
        rig.apply()
        rig.frame()
        assertEquals(Screen.Drawer, rig.stack.top)
        assertEquals("shown on the first frame after the grid goes", 1f, rig.state.fade.at(rig.now), 0f)
        rig.frame()
        assertTrue("drawn once the grid is gone", inked(landed()))
    }

    @Test
    fun aT8BackToTheHubShowsTheHubThumbAtItsStart() {
        val fake = frozenFake(FakeSet.Demo)
        rig.launcher(MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics))
        val hub = Screen.Music(MusicEntry(rig.stack.entry(), MusicPage.Hub))
        rule.runOnUiThread { rig.stack.push(hub, MoveKind.T2) }
        rig.settle()
        rest()
        assertEquals(hub, rig.stack.top)
        val m = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[hub.entry] as HubModel
        assertNotNull("premise: the hub shows a thumb", hubThumbAt(m, HubGeo(rig.page), m.pivot, m.pane.track.q))
        val fade = m.fade
        val np = Screen.Music(MusicEntry(rig.stack.entry(), MusicPage.NowPlaying))
        rule.runOnUiThread { rig.stack.push(np, MoveKind.T7) }
        rig.apply()
        rig.firstMoveFrame()
        rest()
        assertEquals(np, rig.stack.top)
        advanceTo(rig.now + REOPEN)
        rig.frame()
        assertEquals("the hub thumb has faded under now playing", 0f, fade.at(rig.now), 0f)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rig.apply()
        rig.firstMoveFrame()
        val t = requireNotNull(rig.stack.turn)
        assertEquals(MoveKind.T8, t.kind)
        assertEquals(hub, t.to)
        assertEquals("shown at the T8 start", 1f, fade.at(t.at), 0f)
    }

    companion object {
        private const val APPS = 30
        private const val HALF = 2
        private const val ALPHA = 24
        private const val SLACK = 2
        private const val RIGHT = 6
        private const val TENTHS = 10
        private const val FRAME = 16L
        private const val MOVE_FRAMES = 120
        private const val REOPEN = 3000L
        private const val CLOSE_AFTER = 1000L
        private const val IDLE_MS = 100L
        private const val SLID = 100L
        private const val LAST_MOVE = 784L
        private const val ARGB = 4
        private const val BYTE = 8
        private const val LEVELS = 0xff
        private val HOLD = Tok.scrollbar_hold.toLong()
        private val FADE = Tok.scrollbar_fade.toLong()
    }
}
