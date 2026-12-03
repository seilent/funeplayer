package net.seilent.funeplayer.launcher.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import net.seilent.funekit.Nav
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.Scheme
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.navBand
import net.seilent.funekit.kit.np.NpLayout
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import net.seilent.funekit.screens.host.IdleClock
import net.seilent.funekit.screens.settings.SettingsModel
import net.seilent.funeplayer.WindowBars
import net.seilent.funeplayer.launcher.Prefs
import net.seilent.funeplayer.ui.settings.Look
import net.seilent.funeplayer.ui.settings.SettingKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class LauncherBarsTest : LauncherWindowRig() {
    private val startMs = (Tok.settings_saverStart * MS_PER_S).toLong()
    private val fadeMs = Tok.motion_saverFade.toLong() + FADE_SLACK_MS

    private fun rowTop(m: SettingsModel, i: Int): Int = px(laid.page.board.page_contentTop, laid.page.ppu) + m.tops(m.pivot)[i]

    private fun item(word: String): Float {
        val i = menu.items.indexOf(word)
        assertTrue("premise: the sheet offers $word", i >= 0)
        val pitch = px(Tok.settingsPitch, laid.page.ppu)
        return menu.bottomPx - px(Tok.edge, laid.page.ppu) - (menu.items.size - i) * pitch + pitch / 2f
    }

    @Test
    fun aRowOffOnAButtonsWindowKeepsTheNavBarRow() {
        rowOff()
        windowed()
        assertEquals("premise: the window reads Buttons", Nav.Buttons, laid.raw)
        assertEquals("the row off lays out None", Nav.None, laid.laid)
        val m = settings()
        val rows = m.rows(m.pivot)
        val bar = rows[rows.size - 2]
        assertEquals("NAV BAR comes before the last row", SettingKey.NavBar.name, bar.key)
        assertEquals("NAV BAR reads off", "off", bar.value)
        assertEquals("the screens pivot ends with GESTURES", SettingKey.Gestures.name, rows.last().key)
    }

    @Test
    fun aGestureWindowHasNoNavBarRowAndKeepsTheHandle() {
        rowOff()
        Prefs.of(rule.activity).write(mapOf(Look.SAVER_MODE to "on"))
        val c = IdleClock(now()).also { it.resumed(true, now()) }
        windowed({ _, _, _ -> gesture }, idle = c)
        assertEquals("premise: the window reads Gesture", Nav.Gesture, laid.raw)
        assertEquals("a gesture window lays out as it reads", Nav.Gesture, laid.laid)
        assertTrue("a gesture window keeps its handle under a stored off", reports.last().row)
        val m = settings()
        assertTrue("a gesture window shows no NAV BAR row", m.rows(m.pivot).none { it.key == SettingKey.NavBar.name })
        assertEquals("the screens pivot ends with ART CREDITS", SettingKey.ArtCredits.name, m.rows(m.pivot).last().key)
        playing()
        toNp()
        c.stamp(now())
        frames(startMs)
        until("premise: the saver shows") { reports.last().scene }
        assertTrue("the scene keeps the row", reports.last().row)
        assertFalse("the saver hides the handle", WindowBars().also { it.take(reports.last()) }.shown)
    }

    @Test
    fun theRowOffLaysPagesAndNowPlayingAsNavBarOff() {
        rowOff()
        windowed()
        val s = laid
        assertFalse("the page lays out NAV BAR OFF", s.page.navOn)
        assertEquals("the page content reaches the window bottom", s.page.stdH, s.page.stdContentBottom, 0f)
        assertEquals("no nav band", s.page.heightPx, navBand(s.page).y0)
        assertFalse("now playing lays out NAV BAR OFF", s.np.navOn)
        assertEquals("the rings sit at npRingY", s.np.board.npRingY, NpLayout(s.np).ringYU, 0f)
    }

    private fun bandSwipeMoves(): Pair<Boolean, Boolean> {
        val (_, hub) = hubSongs()
        rule.runOnUiThread {
            hub.pane.track.toRow(ITEM_ROW)
            Snapshot.sendApplyNotifications()
        }
        settle()
        val q = hub.pane.track.q
        val band = px(Tok.gesture_bottom, laid.page.touchPpu)
        assertTrue("premise: the hub list sits mid list", q > 0)
        assertEquals("premise: the hub list reaches the window bottom", laid.page.heightPx, px(laid.page.stdContentBottom, laid.page.stdPpu))
        swipeUp(laid.page.widthPx / 2f, laid.page.heightPx - band / 2f)
        val fromBand = hub.pane.track.q != q
        val was = hub.pane.track.q
        swipeUp(laid.page.widthPx / 2f, laid.page.heightPx - band * 2f)
        return fromBand to (hub.pane.track.q != was)
    }

    @Test
    fun aSwipeUpFromTheBandMovesNoListWhileTheBarIsHidden() {
        rowOff()
        windowed()
        val (fromBand, above) = bandSwipeMoves()
        assertTrue("premise: the same swipe from above the band scrolls the list", above)
        assertFalse("a swipe up from the band moves no list", fromBand)
    }

    @Test
    fun aHiddenSideBarArmsNoBottomBand() {
        rowOff()
        windowed({ _, _, _ -> sideBar })
        assertEquals("premise: the side bar reads Buttons", Nav.Buttons, laid.raw)
        assertEquals("premise: the row off lays out None", Nav.None, laid.laid)
        val (fromBand, above) = bandSwipeMoves()
        assertTrue("premise: the same swipe from above the band scrolls the list", above)
        assertTrue("with no bottom bar a swipe up from the bottom scrolls the list", fromBand)
    }

    @Test
    fun aNavBarPickLaysOutOnceItsSheetHasClosed() {
        windowed()
        val (hub, hubModel) = hubSongs()
        rule.runOnUiThread {
            hubModel.pane.track.toRow(ITEM_ROW)
            Snapshot.sendApplyNotifications()
        }
        settle()
        val hubQ = hubModel.pane.track.q
        assertTrue("premise: the hub list sits mid list with room for the bar", hubQ > 0 && hubModel.pane.track.max - hubQ >= NAV_PX)
        val m = settings()
        assertTrue("premise: the row on lays out NAV BAR ON", laid.page.navOn)
        val view = m.view
        val r = m.rows(m.pivot).indexOfFirst { it.key == SettingKey.NavBar.name }
        assertTrue("premise: the screens pivot holds NAV BAR", r >= 0)
        tap(TAP_X, (rowTop(m, r) + m.heights(m.pivot)[r] / 2).toFloat())
        settle()
        assertEquals("premise: the nav bar sheet is open", OverKind.Sheet, stack.overlay?.kind)
        val listBottom = px(laid.page.board.page_contentTop, laid.page.ppu) + m.view
        assertTrue("premise: the tap scrolled NAV BAR into the list", rowTop(m, r) + m.heights(m.pivot)[r] - m.pane(m.pivot).px <= listBottom)
        val sheetBottom = menu.bottomPx
        val shown = reports.size
        fun drawn(what: String) {
            assertTrue("$what: the page keeps NAV BAR ON", laid.page.navOn)
            assertEquals("$what: the sheet keeps its frame", sheetBottom, menu.bottomPx)
            assertTrue("$what: no report before the re-lay", reports.drop(shown).none { !it.row })
        }
        rule.runOnUiThread { Prefs.of(rule.activity).write(mapOf(Look.NAV_BAR to "off")) }
        repeat(OPEN_FRAMES) {
            frame()
            drawn("the sheet open")
        }
        assertEquals("premise: the sheet is still open", OverKind.Sheet, stack.overlay?.kind)
        assertFalse("premise: the sheet is not closing", stack.overlay?.closing ?: true)
        assertEquals("premise: the change reached the page under its sheet", "off", m.rows(m.pivot)[r].value)
        tap(TAP_X, item("off"))
        var n = 0
        while (stack.overlay != null) {
            drawn("the sheet closing")
            frame()
            assertTrue("premise: the sheet closes", ++n < MAX_FRAMES)
        }
        val before = m.pane(m.pivot).px
        assertEquals("premise: the sheet's drop rests the list at its end", m.base(m.pivot), before)
        while (laid.page.navOn) {
            assertTrue("no report before the re-lay", reports.drop(shown).none { !it.row })
            frame()
            assertTrue("the re-lay lands once the stack is still", ++n < MAX_FRAMES)
        }
        assertFalse("the frame of the re-lay reports the row off", reports.last().row)
        assertEquals("the pick keeps the row off", "off", Prefs.of(rule.activity).values.value[Look.NAV_BAR])
        assertNull("the sheet is gone", stack.overlay)
        assertEquals("the settings list reaches the window bottom", view + NAV_PX, m.view)
        assertEquals("the re-lay keeps the list's scroll, clamped to the longer list's end", minOf(before, m.base(m.pivot)), m.pane(m.pivot).px)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        until("premise: back on the hub") { stack.phase == Phase.Rest && stack.top == hub }
        assertEquals("the hub's first row keeps its y", hubQ, hubModel.pane.track.q)
    }

    @Test
    fun aGrayBackgroundLandsOnceItsSheetHasClosedAndNotUnderTheSaver() {
        Prefs.of(rule.activity).write(mapOf(Look.SAVER_MODE to "on"))
        val c = IdleClock(now()).also { it.resumed(true, now()) }
        windowed(idle = c)
        val m = settings()
        val r = m.rows(m.pivot).indexOfFirst { it.key == SettingKey.Quickplay.name }
        assertTrue("premise: QUICKPLAY is on the pivot", r >= 0)
        tap(TAP_X, (rowTop(m, r) + m.heights(m.pivot)[r] / 2).toFloat())
        settle()
        assertEquals("premise: the quickplay sheet is open", OverKind.Sheet, stack.overlay?.kind)
        assertEquals("premise: the ground starts black", Scheme.Black, Ink.scheme)
        rule.runOnUiThread { Prefs.of(rule.activity).write(mapOf(Look.BACKGROUND to "gray")) }
        repeat(OPEN_FRAMES) {
            frame()
            assertEquals("a stored gray under an open sheet keeps the black ground", Scheme.Black, Ink.scheme)
        }
        tap(TAP_X, item("on"))
        var n = 0
        while (Ink.scheme != Scheme.Dark) {
            frame()
            assertTrue("the gray ground lands once the sheet has closed", ++n < MAX_FRAMES)
        }
        assertNull("the sheet is gone", stack.overlay)
        playing()
        toNp()
        c.stamp(now())
        frames(startMs)
        until("premise: the saver shows") { reports.last().scene }
        rule.runOnUiThread { Prefs.of(rule.activity).write(mapOf(Look.BACKGROUND to "black")) }
        repeat(OPEN_FRAMES) {
            frame()
            assertEquals("the saver up holds the gray ground", Scheme.Dark, Ink.scheme)
        }
        tap(TAP_X, laid.page.heightPx / 2f)
        frames(fadeMs)
        until("the black ground lands once the saver has gone") { Ink.scheme == Scheme.Black }
    }

    @Test
    fun aFreshInstallDrawsTheHomeOnTheBlackGround() {
        windowed()
        assertNull("premise: no background is stored", Prefs.of(rule.activity).values.value[Look.BACKGROUND])
        assertNull("premise: the home is shown", stack.top)
        val v = rule.activity.findViewById<View>(android.R.id.content)
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(Canvas(b)) }
        assertEquals("the home ground clear of its items is black", Color(Tok.color_black).toArgb(), b.getPixel(b.width - 1, b.height / 2))
    }

    @Test
    fun multiWindowKeepsTheBarsRoom() {
        rowOff()
        multi = true
        windowed()
        assertTrue("multi window keeps NAV BAR ON", laid.page.navOn)
        assertEquals("multi window lays out Buttons", Nav.Buttons, laid.laid)
        assertFalse("the call still asks to hide", reports.last().row)
    }

    @Test
    fun aHiddenBarKeepsThePageScale() {
        windowed(afterDispatch)
        dispatch(shown = true)
        val page = laid.page
        val b = built.size
        assertEquals("premise: the visible read takes the shown bar", NAV_PX, visibleBottoms.last())
        val n = visibleBottoms.size
        dispatch(shown = false)
        assertTrue("premise: the probe composed at the hide", visibleBottoms.size > n)
        assertEquals("premise: the visible read takes the hidden bar", 0, visibleBottoms.last())
        assertEquals("a hide composes no launcher", b, built.size)
        assertSame(page, laid.page)
    }

    @Test
    fun aFirstCompositionWithNoInsetsComposesWhenTheyLand() {
        rowOff()
        windowed(afterDispatch)
        assertTrue("the first composition draws the ground", built.isEmpty())
        assertEquals("premise: no visible bar before the insets land", 0, visibleBottoms.last())
        dispatch(shown = false)
        assertTrue("the launcher leaves the ground", built.isNotEmpty())
        assertEquals(Nav.None, laid.laid)
    }

    @Test
    fun theImesRiseAndFallReachTheReportAndTheFallHidesTheBarAgain() {
        rowOff()
        windowed()
        val bars = WindowBars()
        bars.take(reports.last())
        assertFalse("premise: the row off hides the bar", bars.shown)
        val n = reports.size
        dispatch(shown = true, ime = IME_PX)
        assertEquals("the IME's rise makes one report", n + 1, reports.size)
        assertTrue("the IME's rise reaches the report", reports.last().ime)
        assertFalse("the rise keeps the row off", reports.last().row)
        assertFalse("the rise asks nothing", bars.take(reports.last()))
        dispatch(shown = true)
        assertEquals("the IME's fall makes one report", n + 2, reports.size)
        assertFalse("the IME's fall reaches the report", reports.last().ime)
        assertTrue("the fall asks for the bars again", bars.take(reports.last()))
        assertFalse("the fall hides the bar again", bars.shown)
    }

    @Test
    fun theSaverHidesTheBarAndKeepsTheLayout() {
        Prefs.of(rule.activity).write(mapOf(Look.SAVER_MODE to "on"))
        val c = IdleClock(now()).also { it.resumed(true, now()) }
        windowed(idle = c)
        playing()
        toNp()
        val page = laid.page
        assertTrue("premise: the row on reports the bar shown", reports.last().row && !reports.last().scene)
        c.stamp(now())
        frames(startMs)
        until("premise: the saver shows") { reports.last().scene }
        frame()
        assertTrue("the scene keeps the row", reports.last().row)
        assertSame("the scene keeps the layout", page, laid.page)
        tap(TAP_X, page.heightPx / 2f)
        frame()
        assertTrue("the fade keeps the bar hidden", reports.last().scene)
        frames(fadeMs)
        until("the bar comes back once the saver has faded") { !reports.last().scene }
        assertSame(page, laid.page)
    }

    companion object {
        const val TAP_X = 360f
        const val MS_PER_S = 1000f
        const val FADE_SLACK_MS = 100L
        const val IME_PX = 600
    }
}
