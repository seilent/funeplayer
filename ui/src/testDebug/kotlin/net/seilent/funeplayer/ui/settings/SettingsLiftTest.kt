package net.seilent.funeplayer.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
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
import net.seilent.funekit.api.engine.Crossfeed
import net.seilent.funekit.api.engine.Output
import net.seilent.funekit.api.engine.ReplayGain
import net.seilent.funekit.api.engine.Sound
import net.seilent.funekit.api.engine.Tube
import net.seilent.funekit.screens.settings.HeaderLook
import net.seilent.funekit.screens.settings.SETTINGS
import net.seilent.funekit.screens.settings.SettingRow
import net.seilent.funekit.screens.settings.SettingsDraw
import net.seilent.funekit.screens.settings.SettingsId
import net.seilent.funekit.screens.settings.SettingsLayer
import net.seilent.funekit.screens.settings.SettingsModel
import net.seilent.funekit.screens.settings.rememberSettingsChrome
import net.seilent.funekit.screens.settings.rememberSettingsDraw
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
@Config(sdk = [35], qualifiers = "w720dp-h1440dp-mdpi")
class SettingsLiftTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val sound = Sound(false, 0, ReplayGain.Off, 0f, Crossfeed.Off, WIDTH_OFF, Tube.Off, Output.System, null, null, null)
    private val info = SettingsInfo(version = "0.1.0", sound = sound)
    private val unitDensity = Density(1f)
    private val fonts = createFontFamilyResolver(RuntimeEnvironment.getApplication())
    private val measurer = TextMeasurer(fonts, unitDensity, LayoutDirection.Ltr)
    private val covers = Covers(RuntimeEnvironment.getApplication().resources)
    private lateinit var m: SettingsModel
    private lateinit var draw: SettingsDraw

    private fun page(): Scale {
        val s = scale(Window(HD_W, HD_H, SDK, none, none, none, none, none), Nav.None, Surface.Page)
        m = SettingsModel(1L, SettingsId(SETTINGS)).also {
            it.pivots = settingRows(info)
            it.pivot = it.names.indexOf(EFFECTS)
        }
        val bands = groundBands(s.heightPx, true)
        rule.setContent {
            FuneTheme(s) {
                val a = remember { Arbiter(s) }
                val c = rememberSettingsChrome(s, m, HeaderLook.Settings)
                val d = rememberSettingsDraw(m, s, Ink.white, true)
                draw = d
                Box(Modifier.fillMaxSize().arbiter(a, Swipes(edges = false, bottom = false, turn = false, acts = { false }, onSwipe = { _, _ -> }))) {
                    SettingsLayer(m, d, c, a, bands, { rule.mainClock.currentTime }, live = true, visible = true, frozen = false, snap = 0, onBack = {}, onTap = {})
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        return s
    }

    private fun panelTop(s: Scale, row: SettingRow): Int {
        val sh = valueSheet(row)
        val menu = Menu()
        menu.open(sh.form, sh.title, sh.items, 0L, sh.readOnly, sh.mixedRow, lead = sh.lead)
        menu.value(sh.focus, sh.mark, sh.wrap, 0L)
        menu.frame(px(Tok.statusTop + Tok.statusHeight, s.stdPpu), s.heightPx)
        menu.settle(menu.plan(menuInk(measurer, fonts, menu, s, unitDensity, true, covers)))
        return menu.panelTop
    }

    private fun rowTop(r: Int): Int = rule.runOnIdle {
        draw.top + m.lists.first().state.layoutInfo.visibleItemsInfo.first { it.index == r }.offset
    }

    private fun frames() {
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.waitForIdle()
    }

    @Test
    fun aLiftMovesAnEffectsListWhoseRowsFitTheViewAndTheDropBringsItBack() {
        val s = page()
        val p = m.pivot
        assertTrue("premise: the effects pivot is shown", p >= 0)
        assertTrue("premise: the effects rows fit the view, ${m.content(p)} in ${draw.view}", m.content(p) <= draw.view)
        val r = m.rows(p).indexOfFirst { it.key == SettingKey.Tube.name }
        val y = panelTop(s, m.rows(p)[r]) - px(Tok.gutter, s.ppu)
        val rest = rowTop(r)
        assertTrue("premise: the TUBE row ends under its sheet's panel, ${rest + m.heights(p)[r]} against $y", rest + m.heights(p)[r] > y)
        rule.runOnIdle {
            m.down(r, rule.mainClock.currentTime)
            m.cancel(rule.mainClock.currentTime)
            m.edit(SettingKey.Tube.name, true)
            assertTrue("premise: the row is lifted", m.lift(px(s.board.page_contentTop, s.ppu), y))
            m.poke()
        }
        frames()
        val lifted = rowTop(r)
        assertTrue("under the open sheet the edited row ends above its panel: ${lifted + m.heights(p)[r]} against $y", lifted + m.heights(p)[r] <= y)
        rule.runOnIdle {
            m.drop(Tok.motion_scroll)
            m.endEdit()
            m.poke()
        }
        frames()
        assertEquals("after the close the row is back where the lift took it from", rest, rowTop(r))
        assertEquals(0, rule.runOnIdle { m.pane(p).reach })
    }

    private companion object {
        const val HD_W = 720
        const val HD_H = 1440
        const val SDK = 35
        const val WIDTH_OFF = 100
        const val SETTLE = 1000L
    }
}
