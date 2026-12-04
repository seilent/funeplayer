package net.seilent.funeplayer.launcher.ui

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.rememberTextMeasurer
import net.seilent.funekit.Dpi
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Platform
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.core.Section
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.groundBands
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.rememberChrome
import net.seilent.funekit.kit.scrub.Scrub
import net.seilent.funekit.kit.scrub.ScrubZone
import net.seilent.funekit.kit.touch.Arbiter
import net.seilent.funekit.kit.touch.Kind
import net.seilent.funekit.kit.touch.ListTouch
import net.seilent.funekit.kit.touch.RowSpec
import net.seilent.funekit.kit.touch.Swipes
import net.seilent.funekit.kit.touch.arbiter
import net.seilent.funekit.kit.touch.rememberListTouch
import net.seilent.funekit.scale
import net.seilent.funeplayer.launcher.AppEntry
import net.seilent.funeplayer.launcher.AppModel
import net.seilent.funeplayer.launcher.Apps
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
@Config(sdk = [35])
class DrawerScrubTest {
    @get:Rule
    val rule = createComposeRule()

    private val none = Insets(0, 0, 0, 0)
    private val s = scale(Window(240, 320, 35, none, none, none, none, none), Nav.None, Surface.Page)
    private lateinit var touch: ListTouch
    private lateinit var drawer: Drawer

    private val labels = listOf("0 Red", "1 Red", "2 Red", "3 Red", "4 Red", "5 Red") +
        listOf("Aa", "Ab", "Ac", "Ad", "Ae", "Af") +
        listOf("Ma", "Mb", "Mc", "Md", "Me", "Mf") +
        listOf("Za", "Zb", "Zc", "Zd", "Ze", "Zf") +
        listOf("ヤア", "ヤイ", "ヤウ", "ヤエ", "ヤオ", "ヤカ")

    private val entries = labels.mapIndexed { i, l -> AppEntry("p$i", "p$i.Main", 0, l, 1, 100) }
    private val rows = drawerRows(AppModel.sorted(entries))
    private val shown = mutableStateOf(rows)
    private val p2160 = scale(Window(1080, 2160, 34, none, none, none, none, none, Dpi(403.411f, 403.411f, 440, 1080, 2160, 1, 1080, 2160)), Nav.None, Surface.Page)

    private fun drawerLayer(s: Scale = this.s, onJump: (Int) -> Unit = {}) {
        val geo = DrawerGeo(s)
        val apps = Apps(RuntimeEnvironment.getApplication(), Handler(Looper.getMainLooper()))
        rule.setContent {
            FuneTheme(s) {
                val a = remember { Arbiter(s) }
                touch = rememberListTouch(Kind.List, s, rows = RowSpec(geo.pitch, geo.bottom - geo.top))
                val counted = remember { arrayOfNulls<List<DrawerRow>>(1) }
                val chrome = rememberChrome(s, DRAWER, emptyList())
                val d = remember(chrome) { Drawer(s, chrome, DrawerState().also { it.reset(rows) }) }
                drawer = d
                val rs = shown.value
                SideEffect {
                    touch.onScroll = { d.afterScroll(rs, touch.px, it) }
                    if (counted[0] !== rs) {
                        touch.count(rs.size, drawerAnchor(counted[0], rs, touch.first))
                        counted[0] = rs
                    }
                }
                val m = rememberTextMeasurer()
                val fonts = LocalFontFamilyResolver.current
                val density = LocalDensity.current
                Box(Modifier.pxSize(s.widthPx, s.heightPx).arbiter(a, Swipes(false, false, false, { false }, { _, _ -> }))) {
                    DrawerLayer(
                        d, rs, { d.ink(m, fonts, density, it, true, null) },
                        groundBands(s.heightPx, true), apps, a, touch, { 0L }, { 0L }, Ink.white, true,
                        live = true, visible = true, poke = {}, onBack = {}, onJump = onJump, onLaunch = { _, _ -> },
                    )
                }
            }
        }
    }

    @Test
    fun aScrubDragLandsEachOfTheThirtyEightBuckets() {
        drawerLayer()
        assertEquals(listOf(0, 7, 14, 21, 28), rows.indices.filter { rows[it].app == null })
        val divider = mapOf(0 to 0, 1 to 7, 13 to 14, 26 to 21, 34 to 28)
        val want = List(1) { 0 } + List(6) { 1 } + List(13) { 13 } + List(10) { 26 } + List(8) { 34 }
        val top = 98f
        val height = 320f - top
        for (b in 0 until Section.count) {
            val y = top + (b + 0.5f) * height / Section.count
            val down = if (y - top < height / 2) top + height * 3 / 4 else top + height / 4
            rule.onRoot().performTouchInput {
                down(Offset(width - 5f, down))
                moveTo(Offset(width - 5f, (down + y) / 2))
                moveTo(Offset(width - 5f, y))
                up()
            }
            rule.waitForIdle()
            assertEquals("bucket $b", divider.getValue(want[b]) * 55, touch.px)
            assertEquals("bucket $b", divider.getValue(want[b]), touch.state.firstVisibleItemIndex)
            assertEquals("bucket $b", 0, touch.state.firstVisibleItemScrollOffset)
            val focus = divider.getValue(want[b]) + 1
            assertEquals("bucket $b", focus, drawer.focus.row)
            assertTrue("bucket $b", focus * 55 >= touch.px && (focus + 1) * 55 <= touch.px + 222)
        }
    }

    @Test
    fun aScrubUpFromTheEndFocusesTheLettersFirstApp() {
        drawerLayer()
        val top = 98f
        val height = 320f - top
        rule.runOnIdle {
            touch.toRow(28)
            drawer.focus.set(29, rows.size, 0L, false)
        }
        rule.waitForIdle()
        assertEquals(1540, touch.px)
        val down = top + height / 4
        assertEquals(29, ((down - top + 1540) / 55).toInt())
        val y = top + 1.5f * height / Section.count
        rule.onRoot().performTouchInput {
            down(Offset(width - 5f, down))
            moveTo(Offset(width - 5f, (down + y) / 2))
            moveTo(Offset(width - 5f, y))
            up()
        }
        rule.waitForIdle()
        assertEquals(385, touch.px)
        assertEquals(8, drawer.focus.row)
    }

    @Test
    fun aJumpGridPickLandsItsDividerAndFocusesTheAppAfterIt() {
        drawerLayer()
        assertEquals(14, rows.indexOfFirst { it.app == null && it.letter == 13 })
        rule.runOnIdle { drawer.jumpTo(rows, touch, 13, 0L) }
        rule.waitForIdle()
        assertEquals(770, touch.px)
        assertEquals(14, touch.state.firstVisibleItemIndex)
        assertEquals(0, touch.state.firstVisibleItemScrollOffset)
        assertEquals(15, drawer.focus.row)
    }

    @Test
    fun theDrawerOpensOnTheFirstAppRowAndATapOnADividerOpensTheJumpGridWithTheFocusLeftThere() {
        var jumped = -1
        drawerLayer(onJump = { jumped = it })
        val top = 98f
        assertEquals(1, drawer.focus.row)
        rule.onRoot().performTouchInput {
            down(Offset(120f, top + 27f))
            up()
        }
        rule.waitForIdle()
        assertEquals(0, jumped)
        assertEquals(1, drawer.focus.row)
    }

    @Test
    fun aDragWhoseFirstWholeRowIsADividerFocusesTheAppRowAfterIt() {
        drawerLayer()
        val pitch = 55
        val top = 98f
        rule.runOnIdle { touch.toRow(5) }
        rule.waitForIdle()
        assertEquals(5 * pitch, touch.px)
        rule.onRoot().performTouchInput {
            down(Offset(120f, top + 42f))
            moveTo(Offset(120f, top + 12f))
            moveTo(Offset(120f, top - 38f))
            moveTo(Offset(120f, top - 88f))
        }
        rule.waitForIdle()
        assertEquals(375, touch.px)
        assertEquals(7, rows.indexOfFirst { it.app == null && it.letter == 1 })
        assertEquals(8, drawer.focus.row)
        rule.onRoot().performTouchInput { up() }
    }

    @Test
    fun rowsSwappedUnderTheOpenDrawerKeepTheFocusOnTheSameApp() {
        drawerLayer()
        rule.runOnIdle { drawer.focus.set(12, rows.size, 0L, false) }
        assertEquals("Ae", rows[12].app?.label)
        val next = drawerRows(AppModel.sorted(entries.filter { it.label != "1 Red" && it.label != "2 Red" }))
        assertEquals(null, next[12].app)
        rule.runOnIdle { shown.value = next }
        rule.waitForIdle()
        assertEquals(10, drawer.focus.row)
        assertEquals("Ae", next[drawer.focus.row].app?.label)
    }

    @Test
    @Config(qualifiers = "w1080dp-h2160dp-mdpi")
    fun onTheP2160PageAScrubLandsEachDividerAtThePagePitch() {
        drawerLayer(p2160)
        val g = DrawerGeo(p2160)
        assertEquals(4.5f, p2160.touchPpu)
        assertEquals(356, g.top)
        assertEquals(2160, g.bottom)
        assertEquals(163, g.pitch)
        val max = rows.size * 163 - (2160 - 356)
        val top = 356f
        val height = 2160f - top
        val zone = Scrub.zone(1080f, height, 99f, Platform.exclusionCapPx(1f).toFloat())
        assertEquals(ScrubZone(981f, 802f, 1080f, 1002f), zone)
        val down = top + (zone.top + zone.bottom) / 2
        for ((b, row) in listOf(1 to 7, 13 to 14, 26 to 21, 34 to 28)) {
            val y = top + (b + 0.5f) * height / Section.count
            val away = if (y < down) down + 300f else down - 300f
            rule.onRoot().performTouchInput {
                down(Offset(width - 5f, down))
                moveTo(Offset(width - 5f, away))
                moveTo(Offset(width - 5f, y))
                up()
            }
            rule.waitForIdle()
            val q = minOf(row * 163, max)
            assertEquals("bucket $b", q, touch.px)
            assertEquals("bucket $b", row + 1, drawer.focus.row)
            assertTrue("bucket $b", (row + 1) * 163 >= q && (row + 2) * 163 <= q + 1804)
        }
    }
}
