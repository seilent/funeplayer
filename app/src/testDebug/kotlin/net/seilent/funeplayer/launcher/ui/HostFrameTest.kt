package net.seilent.funeplayer.launcher.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.runtime.snapshots.Snapshot
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.NpForm
import net.seilent.funekit.kit.quickplay.QuickplayState
import net.seilent.funekit.kit.stack.MovePaint
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funeplayer.launcher.Prefs
import net.seilent.funeplayer.ui.settings.Clock
import net.seilent.funeplayer.ui.settings.Look
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class HostFrameTest : VolumeRig() {
    private val band: Int get() = px(Tok.statusTop + Tok.statusHeight, page.stdPpu)

    private fun shot(): Bitmap {
        apply()
        val v = rule.activity.findViewById<View>(android.R.id.content)
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(Canvas(b)) }
        return b
    }

    private fun rows(b: Bitmap): List<Int> = (0 until minOf(band, b.height)).flatMap { y -> (0 until b.width).map { x -> b.getPixel(x, y) } }

    private fun clock(c: Clock) {
        rule.runOnUiThread { Prefs.of(rule.activity).write(mapOf(Look.CLOCK to c.word)) }
        settle()
    }

    private fun backHome() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        apply()
        until("premise: home settles") { stack.phase == Phase.Rest && stack.pages.isEmpty() }
        settle()
    }

    private fun pushed(s: Screen) {
        rule.runOnUiThread {
            stack.push(s, MoveKind.T2)
            Snapshot.sendApplyNotifications()
        }
        settle()
        until("premise: the push lands") { stack.phase == Phase.Rest }
        settle()
    }

    private fun rowDrawn(): Boolean {
        clock(Clock.H24)
        val on = rows(shot())
        clock(Clock.Off)
        return on != rows(shot())
    }

    private fun t2Rows(): List<Int> {
        rule.runOnUiThread {
            stack.push(Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub)), MoveKind.T2)
            Snapshot.sendApplyNotifications()
        }
        until("premise: the T2 starts") { stack.turn != null && stack.phase != Phase.Rest }
        frames(INTO_MS)
        assertTrue("premise: the T2 still moves", stack.phase != Phase.Rest)
        val r = rows(shot())
        until("premise: the T2 lands") { stack.phase == Phase.Rest }
        return r
    }

    @Test
    fun aT2FromHomeDrawsNoStatusRowInItsMoveFrames() {
        launcher()
        playing()
        t2Rows()
        backHome()
        clock(Clock.H24)
        val on = t2Rows()
        backHome()
        clock(Clock.Off)
        val off = t2Rows()
        toNp()
        val npOff = rows(shot())
        clock(Clock.H24)
        assertNotEquals("premise: now playing's row differs with the clock on and off", rows(shot()), npOff)
        assertEquals("the T2 frames draw the same status band with the clock on and off", on, off)
    }

    @Test
    fun noPageOrHomeDrawsAStatusRowAtRest() {
        var quick: QuickplayState? = null
        launcher(apps = APPS, onQuickplay = { quick = it })
        playing()
        val drawn = mutableListOf<String>()
        if (rowDrawn()) drawn += "home"
        pushed(Screen.Drawer)
        if (rowDrawn()) drawn += "the drawer"
        backHome()
        pushed(Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub)))
        if (rowDrawn()) drawn += "the hub"
        backHome()
        pushed(Screen.Settings(stack.entry()))
        if (rowDrawn()) drawn += "settings"
        backHome()
        rule.runOnUiThread {
            requireNotNull(quick).pan.show(true, now())
            Snapshot.sendApplyNotifications()
        }
        settle()
        assertTrue("premise: the Quickplay front is up", requireNotNull(quick).pan.front)
        if (rowDrawn()) drawn += "the Quickplay front"
        toNp()
        assertTrue("premise: now playing's row differs with the clock on and off", rowDrawn())
        assertEquals("the pages that draw a status row at rest", emptyList<String>(), drawn)
    }

    @Test
    fun aT8BackToTheQuickplayFrontClosesWithTheFrontForm() {
        var paint: MovePaint? = null
        var quick: QuickplayState? = null
        launcher(onMove = { paint = it }, onQuickplay = { quick = it })
        playing()
        rule.runOnUiThread {
            requireNotNull(quick).pan.show(true, now())
            Snapshot.sendApplyNotifications()
        }
        settle()
        assertTrue("premise: the Quickplay front is up", requireNotNull(quick).pan.front)
        toNp()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        apply()
        until("the back runs a T8") { stack.turn?.kind == MoveKind.T8 }
        assertEquals(NpForm.Front, requireNotNull(paint).npForm)
    }

    companion object {
        const val INTO_MS = 50L
        const val APPS = 3
    }
}
