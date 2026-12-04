package net.seilent.funeplayer.launcher.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.rememberTextMeasurer
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.kit.Edges
import net.seilent.funekit.kit.home.HomeGeo
import net.seilent.funekit.kit.home.HomeMenu
import net.seilent.funekit.kit.home.homeInk
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.touch.Arbiter
import net.seilent.funekit.kit.touch.Edge
import net.seilent.funekit.kit.touch.Kind
import net.seilent.funekit.kit.touch.ListTouch
import net.seilent.funekit.kit.touch.Swipes
import net.seilent.funekit.kit.touch.arbiter
import net.seilent.funekit.kit.touch.rememberListTouch
import net.seilent.funekit.scale
import net.seilent.funekit.screens.host.HomeLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class HomeCutTest {
    @get:Rule
    val rule = createComposeRule()

    private val none = Insets(0, 0, 0, 0)
    private val s = scale(Window(V1_W, V1_H, SDK, none, none, none, none, none), Nav.None, Surface.Home)
    private val keys = homeKeys(false)
    private val geo = HomeGeo(s, keys.size)
    private val menu = HomeMenu(keys.size)
    private lateinit var touch: ListTouch
    private var clock = 0L

    private fun home() {
        rule.setContent {
            FuneTheme(s) {
                val a = remember { Arbiter(s) }
                touch = rememberListTouch(Kind.List, s, edge = Edge.Lead)
                val m = rememberTextMeasurer()
                val fonts = LocalFontFamilyResolver.current
                val density = LocalDensity.current
                val ink = remember { homeInk(m, fonts, s, density, keys, homeSub("")) }
                Box(Modifier.pxSize(s.widthPx, s.heightPx).arbiter(a, Swipes(false, false, false, { false }, { _, _ -> }))) {
                    HomeLayer(ink, menu, geo, a, touch, { clock }, { clock }, ringLit = true, live = true, visible = true, poke = {}, onSelect = {})
                }
            }
        }
        rule.waitForIdle()
    }

    private fun mid(e: Edges) = Offset((e.x0 + e.x1) / 2f, (e.y0 + e.y1) / 2f)

    private fun cut(at: Offset, premise: () -> Unit) {
        clock = PRESS_AT
        rule.onRoot().performTouchInput { down(at) }
        clock += HELD_MS
        rule.runOnIdle {
            premise()
            touch.cancel()
        }
        rule.onRoot().performTouchInput { moveBy(Offset(0f, 1f)) }
        rule.waitForIdle()
    }

    @Test
    fun aCutGestureClearsTheHomeItemPressAndGlow() {
        home()
        cut(mid(geo.itemHit(ITEM))) { assertEquals("premise: the item glows", ITEM, menu.glow.key) }
        rule.runOnIdle {
            assertNull(menu.glow.key)
            assertFalse(menu.items.stale(clock))
        }
        rule.onRoot().performTouchInput { up() }
    }

    @Test
    fun aCutGestureClearsTheHomeRingPress() {
        home()
        cut(mid(geo.ringHit())) { assertTrue("premise: the ring is held", menu.ring.held) }
        rule.runOnIdle {
            assertFalse(menu.ring.held)
            assertFalse(menu.ring.stale(clock.toFloat()))
            assertEquals(0f, menu.ring.lit(clock.toFloat()), 0f)
        }
        rule.onRoot().performTouchInput { up() }
    }

    companion object {
        private const val SDK = 35
        private const val V1_W = 240
        private const val V1_H = 320
        private const val ITEM = 1
        private const val PRESS_AT = 10_000L
        private const val HELD_MS = 60L
    }
}
