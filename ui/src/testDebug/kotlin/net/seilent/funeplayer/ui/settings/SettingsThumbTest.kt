package net.seilent.funeplayer.ui.settings

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Covers
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.Menu
import net.seilent.funekit.kit.groundBands
import net.seilent.funekit.kit.menuInk
import net.seilent.funekit.kit.touch.Arbiter
import net.seilent.funekit.kit.touch.Swipes
import net.seilent.funekit.kit.touch.arbiter
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.api.ScrobbleView
import net.seilent.funekit.api.engine.Crossfeed
import net.seilent.funekit.api.engine.Output
import net.seilent.funekit.api.engine.ReplayGain
import net.seilent.funekit.api.engine.Sound
import net.seilent.funekit.api.engine.Tube
import net.seilent.funekit.screens.settings.AimKind
import net.seilent.funekit.screens.settings.HeaderLook
import net.seilent.funekit.screens.settings.SETTINGS
import net.seilent.funekit.screens.settings.SettingRow
import net.seilent.funekit.screens.settings.SettingsDraw
import net.seilent.funekit.screens.settings.SettingsId
import net.seilent.funekit.screens.settings.SettingsLayer
import net.seilent.funekit.screens.settings.SettingsModel
import net.seilent.funekit.screens.settings.rememberSettingsChrome
import net.seilent.funekit.screens.settings.rememberSettingsDraw
import net.seilent.funekit.screens.settings.settingsLift
import net.seilent.funekit.screens.settings.valueSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w240dp-h320dp-mdpi")
class SettingsThumbTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val sound = Sound(false, 0, ReplayGain.Off, 0f, Crossfeed.Off, WIDTH_OFF, Tube.Off, Output.System, null, null, null)
    private val info = SettingsInfo(version = "0.1.0", homeOffered = true, sound = sound, scrobble = ScrobbleView(appKey = true), madeUp = MADE_UP)
    private val unitDensity = Density(1f)
    private val fonts = createFontFamilyResolver(RuntimeEnvironment.getApplication())
    private val measurer = TextMeasurer(fonts, unitDensity, LayoutDirection.Ltr)
    private val covers = Covers(RuntimeEnvironment.getApplication().resources)
    private var frozen by mutableStateOf(false)
    private var shown by mutableStateOf(true)
    private var taps = mutableListOf<SettingRow>()
    private lateinit var m: SettingsModel
    private lateinit var draw: SettingsDraw
    private lateinit var s: Scale

    private fun page(pivot: String = EFFECTS) {
        s = scale(Window(V1_W, V1_H, SDK, none, none, none, none, none), Nav.None, Surface.Page)
        m = SettingsModel(1L, SettingsId(SETTINGS)).also {
            it.pivots = settingRows(info)
            it.pivot = it.names.indexOf(pivot)
        }
        val bands = groundBands(s.heightPx, true)
        rule.setContent {
            FuneTheme(s) {
                val a = remember { Arbiter(s) }
                val c = rememberSettingsChrome(s, m, HeaderLook.Settings)
                val d = rememberSettingsDraw(m, s, Ink.white, true)
                draw = d
                Box(Modifier.fillMaxSize().arbiter(a, Swipes(edges = false, bottom = false, turn = false, acts = { false }, onSwipe = { _, _ -> }))) {
                    if (shown) SettingsLayer(m, d, c, a, bands, { rule.mainClock.currentTime }, live = true, visible = true, frozen = frozen, snap = 0, onBack = {}, onTap = { r ->
                        if (r.editable && r.words.isNotEmpty()) {
                            taps += r
                            frozen = true
                        }
                    })
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        assertTrue("premise: the $pivot pivot is shown", m.pivot >= 0)
        assertTrue("premise: the $pivot rows pass the view, ${m.content(m.pivot)} in ${draw.view}", m.content(m.pivot) > draw.view)
    }

    private fun now(): Long = rule.mainClock.currentTime

    private fun frame() {
        rule.runOnIdle { Snapshot.sendApplyNotifications() }
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
    }

    private fun until(t: Long) {
        rule.runOnIdle { Snapshot.sendApplyNotifications() }
        rule.mainClock.advanceTimeBy(t - now(), ignoreFrameDuration = true)
        frame()
    }

    private fun shot(): Bitmap {
        rule.runOnIdle { Snapshot.sendApplyNotifications() }
        val v = rule.activity.findViewById<View>(android.R.id.content)
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(Canvas(b)) }
        return b
    }

    private fun red(b: Bitmap, y: Int): Int = (b.getPixel(V1_W - 1, y) shr RED) and BYTE

    private fun ground(b: Bitmap): Int = red(b, draw.top + draw.view - 1).coerceAtMost(red(b, draw.top))

    private fun topOf(b: Bitmap): Int {
        val g = ground(b)
        return (draw.top until draw.top + draw.view).firstOrNull { red(b, it) > g + SLACK } ?: -1
    }

    private fun showThumb(): Long {
        val t0 = now()
        rule.runOnIdle {
            m.fade.show(t0)
            m.poke()
        }
        frame()
        assertTrue("premise: the settings thumb is shown", topOf(shot()) >= 0)
        return t0
    }

    private fun panelTop(row: SettingRow): Int {
        val sh = valueSheet(row)
        val menu = Menu()
        menu.open(sh.form, sh.title, sh.items, 0L, sh.readOnly, sh.mixedRow, lead = sh.lead)
        menu.value(sh.focus, sh.mark, sh.wrap, 0L)
        menu.frame(px(Tok.statusTop + Tok.statusHeight, s.stdPpu), s.heightPx)
        menu.settle(menu.plan(menuInk(measurer, fonts, menu, s, unitDensity, true, covers)))
        return menu.panelTop
    }

    @Test
    fun aValueSheetOverSettingsHoldsTheSettingsThumb() {
        page()
        val t0 = showThumb()
        val before = shot()
        val top = topOf(before)
        rule.runOnIdle { frozen = true }
        frame()
        assertEquals("premise: no lift ran", AimKind.None, rule.runOnIdle { m.aimKind })
        until(t0 + GONE)
        assertEquals("premise: the live fade is out", 0f, m.fade.at(now()), 0f)
        val later = shot()
        assertEquals("the thumb under the sheet stays where it was", top, topOf(later))
        assertEquals("the thumb under the sheet holds its alpha", red(before, top + PROBE), red(later, top + PROBE))
    }

    @Test
    fun aLiftedSettingsPaneMovesItsThumbWithTheList() {
        page(SYSTEM)
        val p = m.pivot
        val r = m.rows(p).indexOfFirst { it.key == SettingKey.LyricsOnline.name }
        val y = panelTop(m.rows(p)[r]) - px(Tok.gutter, s.ppu)
        val base = m.base(p)
        val reach = settingsLift(m.tops(p), m.heights(p), r, 0, draw.top, y, px(Tok.gutter, s.ppu))
        assertTrue("premise: the lyrics online row's lift passes the list end, $reach against $base", reach > base)
        rule.runOnIdle { m.aimTo(base / HALF, AimKind.Into) }
        until(now() + SETTLE)
        assertEquals("premise: the list rests below its end", base / HALF, rule.runOnIdle { m.pane(p).px })
        val t0 = showThumb()
        val top0 = topOf(shot())
        val end = requireNotNull(draw.thumbAt(p, base)).y0
        assertTrue("premise: the thumb at the list end lies below its place at half the end, $top0 against $end", end > top0)
        rule.runOnIdle {
            m.down(r, now())
            m.cancel(now())
            m.edit(m.rows(p)[r].key, true)
            frozen = true
            assertTrue("premise: the row is lifted", m.lift(draw.top, y))
            assertEquals(AimKind.Lift, m.aimKind)
            m.poke()
        }
        var frames = 0
        while (rule.runOnIdle { m.aimKind } == AimKind.Lift) {
            frame()
            assertTrue("premise: the rise ends", ++frames < MAX_FRAMES)
        }
        frame()
        val risen = shot()
        val top1 = topOf(risen)
        assertTrue("through the rise the thumb moves down with the list: $top0 to $top1", top1 > top0)
        val alpha1 = red(risen, top1 + PROBE)
        until(t0 + GONE)
        assertEquals("premise: the live fade is out", 0f, m.fade.at(now()), 0f)
        val after = shot()
        assertEquals("after the rise the thumb holds its y", top1, topOf(after))
        assertEquals("after the rise the thumb holds its alpha", alpha1, red(after, top1 + PROBE))
        rule.runOnIdle {
            m.drop(Tok.motion_scroll)
            m.endEdit()
            assertEquals("premise: the close drops the lift", AimKind.Drop, m.aimKind)
            m.poke()
        }
        frames = 0
        while (rule.runOnIdle { m.aimKind } == AimKind.Drop) {
            frame()
            val d = shot()
            assertEquals("through the drop the thumb's y follows the list, held at the end by thumbOf", end, topOf(d))
            assertEquals("through the drop the thumb holds its alpha", alpha1, red(d, top1 + PROBE))
            assertTrue("premise: the drop ends", ++frames < MAX_FRAMES)
        }
        frame()
        assertEquals("premise: the list is back at its end", base, rule.runOnIdle { m.pane(p).px })
        assertEquals("the dropped thumb keeps the end's y while the sheet is still there", end, topOf(shot()))
        rule.runOnIdle { frozen = false }
        frame()
        assertEquals("uncovered, the thumb draws the live value, faded", -1, topOf(shot()))
    }

    @Test
    fun aTapAimUnderItsValueSheetMovesTheThumbAndHoldsItWhereTheAimEnds() {
        page()
        val p = m.pivot
        val r = m.rows(p).indexOfFirst { it.key == SettingKey.Crossfeed.name }
        val tops = m.tops(p)
        val heights = m.heights(p)
        val base = m.base(p)
        assertTrue("premise: row $r can sit cut at the view top, its top ${tops[r]} under the end $base", tops[r] < base)
        val start = minOf(base, tops[r] + heights[r] / HALF)
        rule.runOnIdle { m.aimTo(start, AimKind.Into) }
        until(now() + SETTLE)
        assertEquals("premise: the list rests with row $r cut at the view top", start, rule.runOnIdle { m.pane(p).px })
        val y = panelTop(m.rows(p)[r]) - px(Tok.gutter, s.ppu)
        assertTrue("premise: the row's value sheet lifts nothing once the row is in view", settingsLift(tops, heights, r, tops[r], draw.top, y, px(Tok.gutter, s.ppu)) <= 0)
        val t0 = showThumb()
        val open = shot()
        val top0 = topOf(open)
        val alpha0 = red(open, top0 + PROBE)
        val end = requireNotNull(draw.thumbAt(p, tops[r])).y0
        assertTrue("premise: the aim moves the thumb up, $top0 to $end", end < top0)
        rule.onRoot().performTouchInput {
            down(Offset(TAP_X, (draw.top + (tops[r] + heights[r] - start) / HALF).toFloat()))
            up()
        }
        rule.runOnIdle {
            assertTrue("premise: the tap opens the row's value sheet, ${taps.lastOrNull()?.key}", taps.isNotEmpty())
            assertTrue("premise: the sheet covers the page", frozen)
            assertEquals("premise: the tap's aim into view runs under the sheet", AimKind.Into, m.aimKind)
        }
        var frames = 0
        while (rule.runOnIdle { m.aimKind } == AimKind.Into) {
            frame()
            assertTrue("premise: the aim ends", ++frames < MAX_FRAMES)
        }
        frame()
        assertEquals("premise: the list ends at the row's top", tops[r], rule.runOnIdle { m.pane(p).px })
        val aimed = shot()
        assertEquals("under the sheet the thumb's y follows the tap's aim", end, topOf(aimed))
        assertEquals("under the sheet the thumb holds its alpha", alpha0, red(aimed, end + PROBE))
        until(t0 + GONE)
        assertEquals("premise: the live fade is out", 0f, m.fade.at(now()), 0f)
        val later = shot()
        assertEquals("after the aim the thumb holds the y it reached", end, topOf(later))
        assertEquals("after the aim the thumb holds its alpha", alpha0, red(later, end + PROBE))
    }

    @Test
    fun aCancelledAimEffectClearsTheAimKind() {
        page()
        rule.runOnIdle { m.aimTo(m.base(m.pivot), AimKind.Into) }
        frame()
        assertEquals("premise: the aim runs", AimKind.Into, rule.runOnIdle { m.aimKind })
        rule.runOnIdle { shown = false }
        frame()
        assertEquals("a cancelled aim effect clears the kind", AimKind.None, rule.runOnIdle { m.aimKind })
    }

    private companion object {
        const val V1_W = 240
        const val V1_H = 320
        const val SDK = 35
        const val WIDTH_OFF = 100
        const val MADE_UP = "off"
        const val SETTLE = 1000L
        const val GONE = 2600L
        const val MAX_FRAMES = 60
        const val HALF = 2
        const val PROBE = 2
        const val RED = 16
        const val BYTE = 255
        const val SLACK = 4
        const val TAP_X = 120f
    }
}
