package net.seilent.funeplayer.ui.settings

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.groundBands
import net.seilent.funekit.kit.touch.Arbiter
import net.seilent.funekit.kit.touch.Swipes
import net.seilent.funekit.kit.touch.arbiter
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.screens.settings.HeaderLook
import net.seilent.funekit.screens.settings.SETTINGS
import net.seilent.funekit.screens.settings.SettingsDraw
import net.seilent.funekit.screens.settings.SettingsId
import net.seilent.funekit.screens.settings.SettingsLayer
import net.seilent.funekit.screens.settings.SettingsModel
import net.seilent.funekit.screens.settings.rememberSettingsChrome
import net.seilent.funekit.screens.settings.rememberSettingsDraw
import org.junit.Assert.assertEquals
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
class SettingsClipTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val info = SettingsInfo(
        listOf(SettingsFolder("content://a/tree/primary%3AMusic", "Music", true)), false, SONGS, "0.1.0",
        homeHeld = true, homeOffered = true, access = false, madeUp = MADE_OFF,
    )
    private lateinit var m: SettingsModel
    private lateinit var draw: SettingsDraw

    private fun page(): Scale {
        val nav = Insets(0, 0, 0, px(Tok.navH, 1f))
        val s = scale(Window(V1_W, V1_H, SDK, none, nav, none, none, none), Nav.Buttons, Surface.Page)
        m = SettingsModel(1L, SettingsId(SETTINGS)).also {
            it.pivots = settingRows(info)
            it.pivot = SYSTEM
        }
        assertEquals("premise: the system pivot", "system", m.names[SYSTEM])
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

    private fun shot(): Bitmap {
        val v = rule.activity.findViewById<View>(android.R.id.content)
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(Canvas(b)) }
        return b
    }

    private fun same(what: String, a: Bitmap, b: Bitmap, y0: Int, y1: Int) {
        var diff = 0
        for (y in y0 until y1) for (x in 0 until V1_W) if (a.getPixel(x, y) != b.getPixel(x, y)) diff++
        assertEquals("$what: rows y $y0 to $y1 drew no ink while the list overscrolls", 0, diff)
    }

    private fun frames() {
        rule.mainClock.advanceTimeBy(FRAMES)
        rule.waitForIdle()
    }

    private fun over(): Float = rule.runOnIdle { m.lists.first().over }

    @Test
    fun aPullAtTheTopDrawsNoRowIntoTheNavBand() {
        val s = page()
        assertTrue("premise: NAV BAR ON", s.navOn)
        assertTrue("premise: the rows reach the content bottom", m.content(SYSTEM) > draw.view)
        val rest = shot()
        rule.onRoot().performTouchInput {
            down(Offset(TAP_X, (draw.top + PULL_FROM).toFloat()))
            moveBy(Offset(0f, PULL))
            moveBy(Offset(0f, PULL))
        }
        frames()
        assertTrue("premise: the list is pulled past its top, over ${over()}", over() < 0f)
        same("nav band", rest, shot(), draw.bottom, s.heightPx)
        rule.onRoot().performTouchInput { up() }
    }

    @Test
    fun aPullAtTheEndDrawsNoRowIntoThePivotBand() {
        page()
        rule.onRoot().performTouchInput {
            down(Offset(TAP_X, (draw.bottom - PULL_FROM).toFloat()))
            moveBy(Offset(0f, -PULL))
            moveBy(Offset(0f, -2 * draw.view.toFloat()))
            up()
        }
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.waitForIdle()
        assertEquals("premise: the list rests at its end", m.limit(SYSTEM), rule.runOnIdle { m.pane(SYSTEM).px })
        val rest = shot()
        rule.onRoot().performTouchInput {
            down(Offset(TAP_X, (draw.bottom - PULL_FROM).toFloat()))
            moveBy(Offset(0f, -PULL))
            moveBy(Offset(0f, -PULL))
        }
        frames()
        assertTrue("premise: the list is pulled past its end, over ${over()}", over() > 0f)
        same("pivot band", rest, shot(), 0, draw.top)
        rule.onRoot().performTouchInput { up() }
    }

    private companion object {
        const val V1_W = 240
        const val V1_H = 320
        const val SDK = 35
        const val SONGS = 1293
        const val SYSTEM = 5
        const val TAP_X = 120f
        const val PULL_FROM = 20
        const val PULL = 60f
        const val SETTLE = 2000L
        const val FRAMES = 48L
    }
}
