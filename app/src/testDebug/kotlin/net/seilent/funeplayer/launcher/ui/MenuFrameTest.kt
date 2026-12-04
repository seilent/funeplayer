package net.seilent.funeplayer.launcher.ui

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.ViewModelProvider
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Roles
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Menu
import net.seilent.funekit.kit.home.HomeGeo
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.rolePx
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funeplayer.engine.CoreFile
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funekit.screens.settings.SettingsModel
import net.seilent.funeplayer.ui.settings.SYSTEM
import net.seilent.funeplayer.ui.settings.SettingKey
import org.junit.Assert.assertEquals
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
class MenuFrameTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private var page by mutableStateOf(scale(window(none, none), Nav.None, Surface.Page))
    private val apps by lazy { Apps(RuntimeEnvironment.getApplication(), Handler(Looper.getMainLooper())) }

    private fun window(nav: Insets, gestures: Insets) = Window(A105_W, A105_H, SDK, none, nav, gestures, none, none)

    private fun settle() {
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.waitForIdle()
        sync()
    }

    private fun sync() {
        val d = rule.mainClock.currentTime - SystemClock.uptimeMillis()
        if (d > 0) ShadowSystemClock.advanceBy(Duration.ofMillis(d))
    }

    private fun tap(x: Float, y: Float) {
        rule.onRoot().performTouchInput {
            down(Offset(x, y))
            up()
        }
    }

    private class Opened(val stack: PageStack<Screen>, val menu: Menu, val m: SettingsModel, val row: Int)

    private fun openSheet(home: Scale, start: Scale, key: SettingKey, items: Int): Opened {
        lateinit var stack: PageStack<Screen>
        lateinit var menu: Menu
        page = start
        rule.setContent {
            FuneTheme(page) {
                val used = page
                Box(Modifier.pxSize(used.widthPx, used.heightPx)) {
                    LauncherPages(apps, { null }, home, used, 0, false, {}, onMenu = { menu = it }) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        val keys = homeKeys(false)
        val item = keys.indexOf(HomeKey.Settings)
        val em = rolePx(Roles.homeItem, home, home.stdPpu)
        tap(px(Tok.homeTextX, home.stdPpu) + em / 2f, Math.round(HomeGeo(home, keys.size).baseline(item) * home.stdPpu) - em / 3f)
        settle()
        val models = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages
        val m = rule.runOnIdle { models.entries.firstNotNullOf { models[it] as? SettingsModel } }
        repeat(m.names.indexOf(SYSTEM) - m.pivot) {
            rule.onRoot().performTouchInput { swipeLeft(A105_W * FROM, A105_W * TO, SWIPE_MS) }
            settle()
        }
        assertEquals("premise: the system pivot is shown", SYSTEM, m.names[m.pivot])
        val r = m.rows(m.pivot).indexOfFirst { it.key == key.name }
        assertTrue("premise: the $key row is on the pivot", r >= 0)
        val contentTop = px(start.board.page_contentTop, start.ppu)
        val contentBottom = px(start.stdContentBottom, start.stdPpu)
        val rest = contentTop + m.tops(m.pivot)[r] + m.heights(m.pivot)[r]
        if (rest > contentBottom) {
            rule.onRoot().performTouchInput { swipeUp(DRAG_FROM, DRAG_TO, DRAG_MS) }
            settle()
        }
        val rowBottom = rest - rule.runOnIdle { m.pane(m.pivot).px }
        assertTrue("premise: the $key row is on screen, $rowBottom against $contentBottom", rowBottom <= contentBottom)
        assertTrue("premise: the $key row is under the content top, ${rowBottom - m.heights(m.pivot)[r]} against $contentTop", rowBottom - m.heights(m.pivot)[r] >= contentTop)
        tap(TAP_X, (rowBottom - m.heights(m.pivot)[r] / 2).toFloat())
        settle()
        assertEquals("premise: the $key sheet is open", OverKind.Sheet, stack.overlay?.kind)
        assertEquals("premise: the $key sheet holds $items items", items, menu.items.size)
        return Opened(stack, menu, m, r)
    }

    private fun openLyricsSheet(home: Scale, start: Scale): Opened = openSheet(home, start, SettingKey.LyricsOnline, 2)

    private fun openMadeUpSheet(home: Scale, start: Scale): Opened {
        CoreFile.write(rule.activity.filesDir, CoreFile.JNI)
        return openSheet(home, start, SettingKey.MadeUp, 3)
    }

    private fun stdHome() = scale(window(none, none), Nav.None, Surface.Home)

    private fun gesturePage() = scale(window(Insets(0, 0, 0, GESTURE_BAR), Insets(GESTURE_SIDE, 0, GESTURE_SIDE, GESTURE_BAR)), Nav.Gesture, Surface.Page)

    private fun buttonsPage() = scale(window(Insets(0, 0, 0, BUTTON_BAR), none), Nav.Buttons, Surface.Page)

    private fun panelOnScreen(start: Scale, bottom: Int) {
        val o = openLyricsSheet(stdHome(), start)
        val y0 = rule.runOnIdle { o.menu.panelTop }
        assertEquals("the frame top is the status band bottom", STATUS_BOTTOM, o.menu.topPx)
        assertEquals("the frame bottom is the content bottom", bottom, o.menu.bottomPx)
        assertEquals("the panel ends at the content bottom", bottom - PANEL_H, y0)
        tap(TAP_X, (y0 + EDGE / 2).toFloat())
        settle()
        assertEquals("a tap inside the panel's top edge keeps the sheet", OverKind.Sheet, o.stack.overlay?.kind)
        tap(TAP_X, (y0 - EDGE / 2).toFloat())
        settle()
        assertNull("a tap just above the panel closes the sheet", o.stack.overlay)
    }

    @Test
    fun aSheetUnderGestureNavigationEndsAtTheWindowBottom() {
        panelOnScreen(gesturePage(), A105_H)
    }

    @Test
    fun aSheetWithTheNavBarOnEndsAtAndroidsBarTop() {
        panelOnScreen(buttonsPage(), A105_H - BUTTON_BAR)
    }

    @Test
    fun aNavBarThatComesOnUnderAnOpenSheetMovesItsFrame() {
        val o = openLyricsSheet(stdHome(), gesturePage())
        assertEquals("premise: the frame bottom is the window bottom", A105_H, o.menu.bottomPx)
        rule.runOnIdle {
            page = buttonsPage()
            Snapshot.sendApplyNotifications()
        }
        settle()
        assertEquals("the sheet stays open", OverKind.Sheet, o.stack.overlay?.kind)
        assertEquals("the frame bottom follows to Android's bar top", A105_H - BUTTON_BAR, o.menu.bottomPx)
        assertEquals("the panel ends at the new content bottom", A105_H - BUTTON_BAR - PANEL_H, rule.runOnIdle { o.menu.panelTop })
    }

    @Test
    fun aValueSheetOnALowerRowLiftsTheRowAboveItsPanel() {
        val start = gesturePage()
        val o = openMadeUpSheet(stdHome(), start)
        val p = o.m.pivot
        val y0 = rule.runOnIdle { o.menu.panelTop }
        assertEquals("premise: the made up sheet ends at the window bottom", A105_H - PANEL_H3, y0)
        val rest = STD_CONTENT_TOP + o.m.tops(p)[o.row] + o.m.heights(p)[o.row]
        assertTrue("premise: at rest the made up row ends under the panel less a gutter, $rest against ${y0 - STD_GUTTER}", rest > y0 - STD_GUTTER)
        val shown = rule.runOnIdle { rest - o.m.pane(p).px }
        assertTrue("the made up row is lifted to end at or above the panel less a gutter, $shown against ${y0 - STD_GUTTER}", shown <= y0 - STD_GUTTER)
    }

    private companion object {
        const val A105_W = 720
        const val A105_H = 1280
        const val SDK = 35
        const val SETTLE = 1000L
        const val SWIPE_MS = 120L
        const val FROM = 0.7f
        const val TO = 0.25f
        const val TAP_X = 360f
        const val DRAG_FROM = 1000f
        const val DRAG_TO = 400f
        const val DRAG_MS = 600L
        const val GESTURE_BAR = 48
        const val GESTURE_SIDE = 90
        const val BUTTON_BAR = 108
        const val STATUS_BOTTOM = 66
        const val EDGE = 48
        const val TITLE_H = 80
        const val PITCH = 129
        const val PANEL_H = EDGE + TITLE_H + 2 * PITCH + EDGE
        const val PANEL_H3 = EDGE + TITLE_H + 3 * PITCH + EDGE
        const val STD_CONTENT_TOP = 360
        const val STD_GUTTER = 36
    }
}
