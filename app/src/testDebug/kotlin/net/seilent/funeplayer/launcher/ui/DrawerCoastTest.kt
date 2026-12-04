package net.seilent.funeplayer.launcher.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import net.seilent.funekit.gen.Tok
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-440dpi")
class DrawerCoastTest {
    private val rig = CoastRig(label = { "${'A' + (it - CoastRig.FIRST) / PER_LETTER} $it" })

    @get:Rule
    val rule = rig.rule

    private fun firstWholeApp(px: Int): Int {
        val k = (px + PITCH - 1) / PITCH
        return if (k in DIVIDERS) k + 1 else k
    }

    @Test
    fun theLayoutIsSevenLettersOfNineAppsAndAShortLastOneOnThePhonePage() {
        assertEquals(DIVIDERS, rig.rows.indices.filter { rig.rows[it].app == null })
        assertEquals(ROWS, rig.rows.size)
        assertEquals(listOf(TOP, PITCH, BOTTOM), listOf(rig.geo.top, rig.geo.pitch, rig.geo.bottom))
    }

    @Test
    fun aFastFlickCoastsOnTheSplineWithTheFocusOnTheFirstWholeAppRowSkippingDividersAndTheThumbShown() {
        rig.launcher()
        rig.openDrawer()
        assertEquals(1, rig.state.focus.row)
        rig.flick(FAST, (TOP + DOWN_ROW * PITCH + PITCH / 2).toFloat())
        val from = rig.drawer.px
        assertTrue(from > PITCH)
        assertEquals(firstWholeApp(from), rig.state.focus.row)
        rig.release()
        assertEquals(FAST, rig.drawer.scroll.v, 0.5f)
        assertEquals(from, rig.drawer.px)
        var frames = 0
        var skipped = 0
        var shown = 0f
        while (rig.drawer.moving) {
            rig.frame()
            val px = rig.drawer.px
            if ((px + PITCH - 1) / PITCH in DIVIDERS) skipped++
            assertEquals("frame $frames at $px", firstWholeApp(px), rig.state.focus.row)
            val fade = rig.state.fade.at(rig.now)
            assertTrue("frame $frames: $fade after $shown", fade >= shown)
            shown = fade
            assertTrue(++frames < MAX_FRAMES)
        }
        val stop = rig.now
        assertEquals(1f, rig.state.fade.at(stop), 0f)
        assertEquals(from + TRAVEL, rig.drawer.px.toFloat(), 1f)
        assertEquals(firstWholeApp(rig.drawer.px), rig.state.focus.row)
        assertTrue(skipped > 0)
        rig.apply()
        rig.frame()
        rig.frame()
        assertEquals(1f, rig.state.fade.at(stop + HOLD - SLACK), 0f)
        assertTrue(rig.state.fade.at(stop + HOLD + SLACK) < 1f)
    }

    @Test
    fun aDownInsideTheCoastStopsItWithNoPressAndNoFocusMove() {
        rig.launcher()
        rig.openDrawer()
        rig.flick(FAST)
        val at = rig.release()
        rig.until(at + DOWN_MS)
        assertTrue(rig.drawer.scroll.flinging)
        val row = rig.state.focus.row
        val press = rig.state.press.revision
        rule.onRoot().performTouchInput { down(Offset(rig.page.widthPx / 2f, rig.page.heightPx / 2f)) }
        assertFalse(rig.drawer.moving)
        val px = rig.drawer.px
        repeat(SOME) {
            rig.frame()
            assertEquals(px, rig.drawer.px)
        }
        rule.onRoot().performTouchInput { up() }
        rig.apply()
        repeat(SOME) { rig.frame() }
        assertEquals(px, rig.drawer.px)
        assertEquals(row, rig.state.focus.row)
        assertEquals(press, rig.state.press.revision)
        assertEquals(null, rig.state.glow.glow.key)
    }

    @Test
    fun aCoastIntoTheListEndCarriesTheOverscrollAndLandsAtTheEnd() {
        rig.launcher()
        rig.openDrawer()
        rig.toRow(NEAR_END)
        rig.flick(FAST)
        rig.release()
        var over = 0f
        var hitV = 0f
        var frames = 0
        while (rig.drawer.moving) {
            val v = rig.drawer.scroll.v
            rig.frame()
            if (over == 0f && rig.drawer.over != 0f) hitV = v
            over = max(over, rig.drawer.over)
            assertTrue(++frames < MAX_FRAMES)
        }
        assertTrue("the coast reaches the end moving", hitV != 0f)
        assertEquals("the end carries the speed times the lead, at most the room", min(abs(hitV) * Tok.motion_overscrollLead / MS_PER_S, ROOM), over, 0.01f)
        assertEquals(END, rig.drawer.px)
        assertEquals(0f, rig.drawer.over, 0f)
    }

    @Test
    fun aRecordedFlickReleasesAtTheTrackersVelocityAndCoastsTheAndroidSplineToItsEnd() {
        rig.launcher()
        rig.openDrawer()
        assertNotNull(rig.rows[(R5.first().second.toInt() - TOP) / PITCH].app)
        rule.onRoot().performTouchInput {
            val x = rig.page.widthPx / 2f
            down(Offset(x, R5[0].second))
            for (i in 1 until R5.size) moveTo(Offset(x, R5[i].second), delayMillis = R5[i].first - R5[i - 1].first)
            advanceEventTime(R5_UP - R5.last().first)
            up()
        }
        val at = rig.release()
        assertEquals(R5_V, rig.drawer.scroll.v, 1f)
        val from = rig.drawer.px
        assertTrue(from + R5_TRAVEL < END)
        var frames = 0
        while (rig.drawer.moving) {
            rig.frame()
            assertTrue(++frames < MAX_FRAMES)
        }
        val stop = rig.now - at
        assertEquals(from + R5_TRAVEL, rig.drawer.px.toFloat(), 1f)
        assertTrue("halts at $stop", stop >= R5_END && stop < R5_END + FRAME)
    }

    companion object {
        private const val FAST = 5043f
        private const val TRAVEL = 1531.42f
        private const val MAX_FRAMES = 200
        private const val HOLD = 1500L
        private const val SLACK = 16L
        private const val DOWN_MS = 300L
        private const val SOME = 5
        private const val NEAR_END = 47
        private const val ROOM = 21f
        private const val MS_PER_S = 1000f
        private const val PER_LETTER = 9
        private val DIVIDERS = listOf(0, 10, 20, 30, 40, 50, 60)
        private const val ROWS = 67
        private const val TOP = 356
        private const val PITCH = 163
        private const val BOTTOM = 2160
        private const val END = ROWS * PITCH - (BOTTOM - TOP)
        private const val DOWN_ROW = 10
        private const val R5_UP = 157L
        private const val R5_V = 6943.076f
        private const val R5_TRAVEL = 2668.06f
        private const val R5_END = 1097L
        private const val FRAME = 16L
        private val R5 = listOf(
            0L to 1647f, 24L to 1647f, 32L to 1647f, 41L to 1642f, 49L to 1627f, 58L to 1601f, 66L to 1569f, 74L to 1534f,
            83L to 1497f, 91L to 1460f, 99L to 1420f, 108L to 1378f, 116L to 1329f, 124L to 1277f, 133L to 1224f,
            141L to 1173f, 149L to 1122f,
        )
    }
}
