package net.seilent.funeplayer.launcher.ui

import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.rememberTextMeasurer
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.Rows
import net.seilent.funekit.kit.groundBands
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.rememberChrome
import net.seilent.funekit.kit.stack.bandTops
import net.seilent.funekit.kit.stack.first
import net.seilent.funekit.kit.stack.last
import net.seilent.funekit.kit.stack.rowTop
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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class DrawerListTest {
    @get:Rule
    val rule = createComposeRule()

    private val none = Insets(0, 0, 0, 0)
    private val s = scale(Window(720, 1280, 35, none, none, none, none, none), Nav.None, Surface.Page)
    private val geo = DrawerGeo(s)
    private lateinit var touch: ListTouch
    private lateinit var drawer: Drawer

    private val entries = (10..38).map { AppEntry("p$it", "p$it.Main", 0, "A$it", 1, 100) }
    private val rows = drawerRows(AppModel.sorted(entries))
    private val shown = mutableStateOf(rows)
    private val launched = mutableListOf<Pair<AppEntry, Rect?>>()
    private var clock = 0L

    private fun drawerLayer() {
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
                        groundBands(s.heightPx, true), apps, a, touch, { clock }, { clock }, Ink.white, true,
                        live = true, visible = true, poke = {}, onBack = {}, onJump = {}, onLaunch = { app, b -> launched += app to b },
                    )
                }
            }
        }
        rule.runOnIdle {
            touch.toRow(6)
            touch.scroll.begin(0f)
            touch.scroll.drag(-10f)
            touch.scroll.endDrag()
        }
        rule.waitForIdle()
        assertEquals(1000, touch.px)
    }

    @Test
    fun theDrawerFixtureHasOneDividerAndTwentyNineApps() {
        assertEquals(30, rows.size)
        assertEquals(listOf(0), rows.indices.filter { rows[it].app == null })
        assertEquals(165, geo.pitch)
        assertEquals(360, geo.top)
        assertEquals(1280, geo.bottom)
    }

    @Test
    fun theMovePaintSideReadsTheListPositionFromTheTouch() {
        drawerLayer()
        val p = DrawerPagePaint(drawer, rows, touch, groundBands(s.heightPx, true), Ink.white, true, { error("no draw") }, 0)
        assertEquals(1000, p.scroll)
        assertEquals(6, p.first())
        assertEquals(11, p.last())
        assertEquals(350, p.rowTop(6))
        assertEquals(1175, p.rowTop(11))
        assertArrayEquals(intArrayOf(360, 515, 680, 845, 1010, 1175, 1280), p.bandTops())
    }

    @Test
    fun theThumbFollowsThePositionAlone() {
        drawerLayer()
        val t = requireNotNull(drawer.thumbAt(30, 1000))
        assertEquals(listOf(708, 531, 720, 763), listOf(t.x0, t.y0, t.x1, t.y1))
    }

    @Test
    fun aRowTapLaunchesWithTheRowBoundsFromTheListBoxClippedAtItsTop() {
        drawerLayer()
        rule.onRoot().performTouchInput {
            down(Offset(360f, 600f))
            up()
        }
        rule.waitForIdle()
        rule.onRoot().performTouchInput {
            down(Offset(360f, 400f))
            up()
        }
        rule.waitForIdle()
        assertEquals(listOf("A16", "A15"), launched.map { it.first.label })
        val e7 = Rows.artSlot(Rows.ring(s, 0, rows[7].model, false))
        val e6 = Rows.artSlot(Rows.ring(s, 0, rows[6].model, false))
        assertEquals(515, requireNotNull(launched[0].second).top - e7.y0)
        assertEquals(360, requireNotNull(launched[1].second).top - e6.y0)
    }

    @Test
    fun aScrollToTheBandFocusesTheFirstWholeRow() {
        drawerLayer()
        rule.runOnIdle {
            assertEquals(1, drawer.focus.row)
            drawer.afterScroll(rows, 1000, 0L)
        }
        assertEquals(7, drawer.focus.row)
    }

    @Test
    fun anInstallAboveTheFirstRowKeepsThatRowAtItsPxAndTheFocusedApp() {
        drawerLayer()
        rule.runOnIdle { drawer.afterScroll(rows, 1000, 0L) }
        assertEquals("A16", rows[drawer.focus.row].app?.label)
        val next = drawerRows(AppModel.sorted(entries + AppEntry("q", "q.Main", 0, "A14a", 1, 100)))
        assertEquals("A14a", next[6].app?.label)
        rule.runOnIdle { shown.value = next }
        rule.waitForIdle()
        assertEquals(1165, touch.px)
        assertEquals("A16", next[drawer.focus.row].app?.label)
    }

    @Test
    fun removingTheFirstRowsAppKeepsThePosition() {
        drawerLayer()
        val next = drawerRows(AppModel.sorted(entries.filter { it.label != "A15" }))
        rule.runOnIdle { shown.value = next }
        rule.waitForIdle()
        assertEquals(1000, touch.px)
    }

    @Test
    fun aDividerDownAfterAnAppRowPressKeepsTheAppRowsGlowFading() {
        drawerLayer()
        rule.runOnIdle { touch.toRow(0) }
        rule.waitForIdle()
        assertEquals("premise: the list at its top", 0, touch.px)
        assertEquals("premise: row $DIVIDER is the divider", null, rows[DIVIDER].app)
        fun y(r: Int) = geo.top + r * geo.pitch - touch.px + geo.pitch / 2f
        val x = s.widthPx / 2f
        val slide = (Tok.touchSlop + Tok.gesture_swipe) / 2 * s.touchPpu
        clock = PRESS_AT
        touchAt { down(Offset(x, y(APP_ROW))) }
        clock += HELD_MS
        touchAt {
            moveTo(Offset(x + slide, y(APP_ROW)))
            up()
        }
        clock += FRAME_MS
        touchAt { down(Offset(x, y(DIVIDER))) }
        rule.runOnIdle {
            assertEquals("the glow stays on row $APP_ROW", APP_ROW, drawer.glow.glow.key)
            assertTrue("row $APP_ROW still fades", (drawer.look(APP_ROW, true, clock).glow ?: 0f) > 0f)
        }
        touchAt {
            moveTo(Offset(x + slide, y(DIVIDER)))
            up()
        }
    }

    private fun touchAt(block: TouchInjectionScope.() -> Unit) {
        rule.onRoot().performTouchInput(block)
        rule.runOnIdle { Snapshot.sendApplyNotifications() }
    }

    @Test
    fun anAppRowPressedInsideTheLastRowsFadeKeepsItFadingOnTheBackGlow() {
        drawerLayer()
        fun y(r: Int) = geo.top + r * geo.pitch - touch.px + geo.pitch / 2f
        val x = s.widthPx / 2f
        val slide = (Tok.touchSlop + Tok.gesture_swipe) / 2 * s.touchPpu
        clock = PRESS_AT
        touchAt { down(Offset(x, y(ROW_A))) }
        clock += HELD_MS
        touchAt {
            moveTo(Offset(x + slide, y(ROW_A)))
            up()
        }
        clock += FRAME_MS
        touchAt { down(Offset(x, y(ROW_B))) }
        rule.runOnIdle {
            val la = drawer.look(ROW_A, true, clock)
            val lb = drawer.look(ROW_B, true, clock)
            assertEquals(ROW_B, drawer.glow.glow.key)
            assertEquals(ROW_A, drawer.glow.back.key)
            assertTrue("row $ROW_A draws on the back glow", la.back && (la.glow ?: 0f) > 0f)
            assertFalse(lb.back)
            assertTrue("row $ROW_B rises from 0", (lb.glow ?: 1f) < (la.glow ?: 0f))
        }
        clock += HELD_MS
        touchAt {
            moveTo(Offset(x + slide, y(ROW_B)))
            up()
        }
        touchAt { down(Offset(x, y(ROW_A))) }
        rule.runOnIdle {
            assertEquals(ROW_A, drawer.glow.glow.key)
            assertEquals("the front glow on row $ROW_B moves to the back", ROW_B, drawer.glow.back.key)
        }
        touchAt {
            moveTo(Offset(x + slide, y(ROW_A)))
            up()
        }
    }

    @Test
    fun aCutGestureClearsTheDrawerRowPressAndGlow() {
        drawerLayer()
        clock = PRESS_AT
        touchAt { down(Offset(s.widthPx / 2f, geo.top + ROW_A * geo.pitch - touch.px + geo.pitch / 2f)) }
        clock += HELD_MS
        rule.runOnIdle {
            assertEquals("premise: the row glows", ROW_A, drawer.glow.glow.key)
            touch.cancel()
        }
        touchAt { moveBy(Offset(0f, 1f)) }
        rule.runOnIdle {
            assertNull(drawer.glow.glow.key)
            assertNull(drawer.glow.back.key)
            assertFalse(drawer.press.stale(clock))
        }
        touchAt { up() }
    }

    companion object {
        private const val PRESS_AT = 10_000L
        private const val HELD_MS = 60L
        private const val FRAME_MS = 16L
        private const val ROW_A = 7
        private const val ROW_B = 9
        private const val DIVIDER = 0
        private const val APP_ROW = 3
    }
}
