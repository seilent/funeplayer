package net.seilent.funeplayer.launcher.ui

import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Menu
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.quickplay.QpData
import net.seilent.funekit.kit.quickplay.QpItem
import net.seilent.funekit.kit.quickplay.QpKind
import net.seilent.funekit.kit.quickplay.QuickplayState
import net.seilent.funekit.kit.quickplay.peekHit
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import net.seilent.funekit.screens.host.QpSource
import net.seilent.funekit.screens.music.hub.HUB_SONGS
import net.seilent.funekit.screens.music.overlay.PIN
import net.seilent.funekit.screens.music.overlay.UNPIN
import net.seilent.funekit.screens.settings.SettingsModel
import net.seilent.funeplayer.launcher.Prefs
import net.seilent.funeplayer.ui.settings.SCREENS
import net.seilent.funeplayer.ui.settings.SettingKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class SettingsLauncherQuickplayTest : VolumeRig() {
    private lateinit var qp: QuickplayState
    private lateinit var menu: Menu

    private fun source(data: QpData) = object : QpSource {
        override val changes: Flow<Any> = flowOf(Unit)

        override suspend fun load(tiles: Int): QpData = data

        override suspend fun art(ref: ArtRef, maxSide: Int): ByteArray? = null

        override suspend fun play(item: QpItem): Boolean = false
    }

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
    }

    private fun drag(): Boolean {
        sync()
        val d = SystemClock.uptimeMillis()
        val x0 = page.widthPx * DRAG_FROM
        val y = page.heightPx - DRAG_Y
        send(MotionEvent.ACTION_DOWN, x0, y, d)
        frame()
        var shown = false
        for (i in 1..DRAG_STEPS) {
            send(MotionEvent.ACTION_MOVE, x0 + i * DRAG_PX, y, d)
            frame()
            shown = shown || qp.pan.shown
        }
        send(MotionEvent.ACTION_UP, x0 + DRAG_STEPS * DRAG_PX, y, d)
        settle()
        settle()
        return shown
    }

    private fun tapPeek() {
        val peek = peekHit(home)
        tap((peek.x0 + peek.x1) / 2f, (peek.y0 + peek.y1) / 2f)
        settle()
        settle()
    }

    private fun item(word: String): Float {
        val i = menu.items.indexOf(word)
        assertTrue("premise: the sheet offers $word", i >= 0)
        val pitch = px(Tok.settingsPitch, page.ppu)
        return menu.bottomPx - px(Tok.edge, page.ppu) - (menu.items.size - i) * pitch + pitch / 2f
    }

    private fun quickplayOff() {
        rule.runOnUiThread {
            stack.push(Screen.Settings(stack.entry()), MoveKind.T2)
            Snapshot.sendApplyNotifications()
        }
        settle()
        until("premise: settings lands") { stack.phase == Phase.Rest && stack.top is Screen.Settings }
        val pages = models().pages
        val m = pages.entries.firstNotNullOf { pages[it] as? SettingsModel }
        rule.runOnUiThread {
            m.switchTo(m.names.indexOf(SCREENS), now())
            Snapshot.sendApplyNotifications()
        }
        settle()
        assertEquals("premise: the screens pivot is shown", SCREENS, m.names[m.pivot])
        val r = m.rows(m.pivot).indexOfFirst { it.key == SettingKey.Quickplay.name }
        assertTrue("premise: QUICKPLAY is on the pivot", r >= 0)
        tap(TAP_X, (px(page.board.page_contentTop, page.ppu) + m.tops(m.pivot)[r] + m.heights(m.pivot)[r] / 2).toFloat())
        settle()
        assertEquals("premise: the quickplay sheet is open", OverKind.Sheet, stack.overlay?.kind)
        tap(TAP_X, item("off"))
        settle()
        assertNull("premise: the pick closes the sheet", stack.overlay)
        assertEquals("off", Prefs.of(rule.activity).values.value["quickplay"])
        back()
        until("premise: home lands") { stack.phase == Phase.Rest && stack.top == null }
    }

    @Test
    fun quickplayOffTakesNoSwipeAndNoPeekTapAndTheSongSheetKeepsThePinVerb() {
        val ids = songs(TILES)
        launcher(qp = source(QpData(null, ids.mapIndexed { k, id -> QpItem(QpKind.Song, id, "t$k", null) }, emptyList(), emptyList(), 1L)), onQuickplay = { qp = it }, onMenu = { menu = it })
        assertTrue("premise: with QUICKPLAY on the drag shows the pane", drag())
        if (qp.pan.front) back()
        assertFalse("premise: the pane is closed", qp.pan.shown)
        tapPeek()
        assertTrue("premise: with QUICKPLAY on a peek tap brings the pane in front", qp.pan.front)
        back()
        assertFalse("premise: the back closes the pane", qp.pan.shown)
        quickplayOff()
        assertFalse("the drag shows no pane", drag())
        assertFalse(qp.pan.front)
        tapPeek()
        assertFalse("a peek tap opens nothing", qp.pan.shown || qp.pan.front)
        hubSongs()
        sync()
        val d = SystemClock.uptimeMillis()
        val y = geo.top + ITEM_ROW * geo.pitch(HUB_SONGS) + geo.pitch(HUB_SONGS) / 2f
        send(MotionEvent.ACTION_DOWN, page.widthPx / 2f, y, d)
        frames(Tok.input_keyHoldMs.toLong() + HOLD_PAST)
        assertEquals("premise: the hold opens the song's sheet", OverKind.Sheet, stack.overlay?.kind)
        assertTrue("the pin verb stays, ${menu.items}", menu.items.any { it == PIN || it == UNPIN })
        send(MotionEvent.ACTION_UP, page.widthPx / 2f, y, d)
        settle()
    }

    companion object {
        const val TILES = 3
        const val DRAG_FROM = 0.4f
        const val DRAG_Y = 200f
        const val DRAG_STEPS = 10
        const val DRAG_PX = 20f
        const val TAP_X = 360f
        const val HOLD_PAST = 100L
    }
}
