package net.seilent.funeplayer.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.kit.Chrome
import net.seilent.funekit.kit.Edges
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.groundBands
import net.seilent.funekit.kit.touch.Arbiter
import net.seilent.funekit.kit.touch.Swipe
import net.seilent.funekit.kit.touch.Swipes
import net.seilent.funekit.kit.touch.arbiter
import net.seilent.funekit.scale
import net.seilent.funekit.api.ScrobbleView
import net.seilent.funekit.api.engine.Crossfeed
import net.seilent.funekit.api.engine.Output
import net.seilent.funekit.api.engine.ReplayGain
import net.seilent.funekit.api.engine.Sound
import net.seilent.funekit.api.engine.Tube
import net.seilent.funekit.screens.settings.HeaderLook
import net.seilent.funekit.screens.settings.SETTINGS
import net.seilent.funekit.screens.settings.SettingsDraw
import net.seilent.funekit.screens.settings.SettingsId
import net.seilent.funekit.screens.settings.SettingsLayer
import net.seilent.funekit.screens.settings.SettingsModel
import net.seilent.funekit.screens.settings.rememberSettingsChrome
import net.seilent.funekit.screens.settings.rememberSettingsDraw
import net.seilent.funekit.screens.settings.settingsCanSwitch
import net.seilent.funekit.screens.settings.settingsSwitch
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class SettingsTouchTest {
    @get:Rule
    val rule = createComposeRule()

    private val none = Insets(0, 0, 0, 0)
    private val v1 = Window(V1_W, V1_H, SDK, none, none, none, none, none)
    private val info = SettingsInfo(
        listOf(SettingsFolder("content://a/tree/primary%3AMusic", "Music", true)), false, SONGS, "0.1.0",
        homeHeld = true, homeOffered = true, madeUp = MADE_OFF,
    )
    private val acts = mutableListOf<SettingsAct>()
    private val taps = mutableListOf<String>()
    private lateinit var m: SettingsModel
    private lateinit var chrome: Chrome
    private lateinit var draw: SettingsDraw

    private fun now() = rule.mainClock.currentTime

    private fun by(s: Swipe) = if (s == Swipe.Left) 1 else -1

    private fun page(pivot: Int = LIB, with: SettingsInfo = info): Scale {
        val s = scale(v1, Nav.None, Surface.Page)
        m = SettingsModel(1L, SettingsId(SETTINGS)).also {
            it.pivots = settingRows(with)
            it.pivot = pivot
        }
        val bands = groundBands(s.heightPx, true)
        rule.setContent {
            FuneTheme(s) {
                val a = remember { Arbiter(s) }
                val c = rememberSettingsChrome(s, m, HeaderLook.Settings)
                val d = rememberSettingsDraw(m, s, Ink.white, true)
                chrome = c
                draw = d
                val swipes = Swipes(
                    edges = false,
                    bottom = false,
                    turn = true,
                    acts = { sw -> (sw == Swipe.Left || sw == Swipe.Right) && settingsCanSwitch(m, by(sw)) },
                    onSwipe = { sw, _ -> if (settingsCanSwitch(m, by(sw))) settingsSwitch(m, c, m.pivot + by(sw), now()) },
                )
                Box(Modifier.fillMaxSize().arbiter(a, swipes)) {
                    SettingsLayer(m, d, c, a, bands, ::now, live = true, visible = true, frozen = false, snap = 0, onBack = {}, onTap = { r ->
                        taps += r.key
                        actOf(r)?.let { acts += it }
                    })
                }
            }
        }
        rule.waitForIdle()
        return s
    }

    private fun mid(e: Edges) = Offset((e.x0 + e.x1) / 2f, (e.y0 + e.y1) / 2f)

    private fun rowY(p: Int, r: Int): Float = (draw.top + m.tops(p)[r] + m.heights(p)[r] / 2).toFloat()

    @Test
    fun aRowTapReturnsItsActAndTakesTheFocus() {
        page()
        rule.onRoot().performTouchInput {
            down(Offset(TAP_X, rowY(LIB, 1)))
            up()
        }
        rule.waitForIdle()
        assertEquals(listOf<SettingsAct>(SettingsAct.Rescan), acts)
        assertEquals(1, m.focusRow(LIB))
    }

    @Test
    fun aDownLightsTheRowAndGlowsItsTitle() {
        page()
        rule.onRoot().performTouchInput { down(Offset(TAP_X, rowY(LIB, 1))) }
        rule.waitForIdle()
        val t = now()
        assertTrue(m.lit.on(1, t))
        assertEquals(1, m.glow.key)
        assertEquals(1f, m.look(LIB, 1, t).title, 0f)
        assertNotNull(m.look(LIB, 1, t).glow)
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
    }

    @Test
    fun aPivotTapSwitchesWithT5() {
        page()
        val p = mid(chrome.pivotBox(DSP))
        rule.onRoot().performTouchInput {
            down(p)
            up()
        }
        rule.waitForIdle()
        assertEquals(DSP, m.pivot)
        assertEquals(DSP, chrome.active)
        assertTrue(acts.isEmpty())
    }

    @Test
    fun aDownDuringADragReturnLandsIt() {
        val s = page()
        rule.mainClock.autoAdvance = false
        rule.runOnIdle {
            val t = now()
            m.drag(DRAG_U, t)
            m.release(t)
            assertTrue(m.motion.active(t))
            assertTrue(m.dragX(t, s.ppu) != 0)
        }
        rule.onRoot().performTouchInput { down(Offset(s.widthPx / 2f, rowY(LIB, 0))) }
        rule.runOnIdle {
            assertFalse("the down lands the return", m.motion.active(now()))
            assertEquals(0, m.dragX(now(), s.ppu))
        }
        rule.onRoot().performTouchInput { up() }
    }

    @Test
    fun aSwipeStepsThePivotAndStopsAtTheEnds() {
        val s = page()
        val w = s.widthPx.toFloat()
        rule.onRoot().performTouchInput { swipeLeft(w * FROM, w * TO, SWIPE_MS) }
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.waitForIdle()
        assertEquals(DSP, m.pivot)
        rule.onRoot().performTouchInput { swipeLeft(w * FROM, w * TO, SWIPE_MS) }
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.waitForIdle()
        assertEquals(SCR, m.pivot)
        rule.onRoot().performTouchInput { swipeLeft(w * FROM, w * TO, SWIPE_MS) }
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.waitForIdle()
        assertEquals(PWR, m.pivot)
        rule.onRoot().performTouchInput { swipeLeft(w * FROM, w * TO, SWIPE_MS) }
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.waitForIdle()
        assertEquals(SYS, m.pivot)
        rule.onRoot().performTouchInput { swipeLeft(w * FROM, w * TO, SWIPE_MS) }
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.waitForIdle()
        assertEquals(SYS, m.pivot)
        rule.onRoot().performTouchInput { swipeRight(w * TO, w * FROM, SWIPE_MS) }
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.waitForIdle()
        assertEquals(PWR, m.pivot)
        rule.onRoot().performTouchInput { swipeRight(w * TO, w * FROM, SWIPE_MS) }
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.waitForIdle()
        assertEquals(SCR, m.pivot)
        rule.onRoot().performTouchInput { swipeRight(w * TO, w * FROM, SWIPE_MS) }
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.waitForIdle()
        assertEquals(DSP, m.pivot)
        rule.onRoot().performTouchInput { swipeRight(w * TO, w * FROM, SWIPE_MS) }
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.waitForIdle()
        assertEquals(LIB, m.pivot)
        rule.onRoot().performTouchInput { swipeRight(w * TO, w * FROM, SWIPE_MS) }
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.waitForIdle()
        assertEquals(0, m.pivot)
        rule.onRoot().performTouchInput { swipeRight(w * TO, w * FROM, SWIPE_MS) }
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.waitForIdle()
        assertEquals(0, m.pivot)
    }

    @Test
    fun aDragThatScrollsTheFocusedRowOutMovesTheFocus() {
        page(pivot = SYS, with = info.copy(scrobble = ScrobbleView(appKey = true)))
        val limit = m.limit(SYS)
        assertTrue("premise: the system pivot with LAST.FM scrolls, limit $limit", limit > 0)
        assertTrue("premise: row 0 leaves the view at the end", m.tops(SYS)[0] < limit)
        assertEquals(0, m.focusRow(SYS))
        val y = rowY(SYS, 0)
        rule.onRoot().performTouchInput {
            down(Offset(TAP_X, y))
            moveTo(Offset(TAP_X, y - DRAG_SLOP))
            moveTo(Offset(TAP_X, y - DRAG))
            up()
        }
        rule.waitForIdle()
        val off = m.pane(SYS).px
        assertTrue("premise: the list scrolled past row 0's top, at $off", off > m.tops(SYS)[0])
        val f = m.focusRow(SYS)
        assertTrue("the focus left row 0", f > 0)
        assertTrue("the focused row $f is whole in the view at $off", m.tops(SYS)[f] >= off && m.tops(SYS)[f] + m.heights(SYS)[f] <= off + m.view)
    }

    private val sounded = info.copy(sound = Sound(false, 0, ReplayGain.Off, 0f, Crossfeed.Off, WIDTH_OFF, Tube.Off, Output.System, null, null, null))

    private fun tapRow(p: Int, r: Int) {
        rule.onRoot().performTouchInput {
            down(Offset(TAP_X, rowY(p, r)))
            up()
        }
        rule.waitForIdle()
    }

    @Test
    fun aTapOnAnEditableRowHandsTheRowToTheHostAndActsOnNothing() {
        page(pivot = EFFECTS_AT, with = sounded)
        val r = m.rows(EFFECTS_AT).indexOfFirst { it.key == SettingKey.Tube.name }
        tapRow(EFFECTS_AT, r)
        assertEquals(listOf(SettingKey.Tube.name), taps)
        assertTrue("its value sheet is the host's", acts.isEmpty())
    }

    @Test
    fun aTapOnSampleRateActsOnNothingAndKeepsTheFocusMove() {
        page(pivot = 0, with = sounded)
        val r = m.rows(0).indexOfFirst { it.key == SettingKey.SampleRate.name }
        assertTrue("premise: sample rate is not the first output row", r > 0)
        tapRow(0, r)
        assertTrue(acts.isEmpty())
        assertEquals(r, m.focusRow(0))
    }

    @Test
    fun aTapOnEqGivesTheOpenEqAct() {
        page(pivot = EFFECTS_AT, with = sounded)
        tapRow(EFFECTS_AT, m.rows(EFFECTS_AT).indexOfFirst { it.key == SettingKey.Eq.name })
        assertEquals(listOf<SettingsAct>(SettingsAct.OpenEq), acts)
    }

    @Test
    fun aTapOnCorrectionEqGivesTheOpenCorrectionAct() {
        page(pivot = EFFECTS_AT, with = sounded)
        tapRow(EFFECTS_AT, m.rows(EFFECTS_AT).indexOfFirst { it.key == SettingKey.Correction.name })
        assertEquals(listOf<SettingsAct>(SettingsAct.OpenCorrection), acts)
    }

    @Test
    fun aCutGestureClearsTheRowLitAndGlow() {
        page()
        rule.onRoot().performTouchInput { down(Offset(TAP_X, rowY(LIB, 1))) }
        rule.waitForIdle()
        assertEquals("premise: the row glows", 1, m.glow.key)
        rule.runOnIdle { m.lists.first().cancel() }
        rule.onRoot().performTouchInput { moveBy(Offset(0f, 1f)) }
        rule.waitForIdle()
        val t = now()
        assertNull(m.glow.key)
        assertNull(m.look(LIB, 1, t).glow)
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
    }

    private companion object {
        const val LIB = 1
        const val DRAG_U = 30f
        const val DSP = 2
        const val SCR = 3
        const val PWR = 4
        const val SYS = 5
        const val EFFECTS_AT = 1
        const val WIDTH_OFF = 100
        const val V1_W = 240
        const val V1_H = 320
        const val SDK = 35
        const val SONGS = 1293
        const val TAP_X = 120f
        const val SWIPE_MS = 120L
        const val SETTLE = 1000L
        const val FROM = 0.7f
        const val TO = 0.25f
        const val DRAG_SLOP = 40f
        const val DRAG = 200f
    }
}
