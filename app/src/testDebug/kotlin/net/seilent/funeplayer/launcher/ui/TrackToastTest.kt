package net.seilent.funeplayer.launcher.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.np.NpLayout
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import net.seilent.funekit.api.Listing
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.MusicPage
import org.junit.Assert.assertArrayEquals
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
class TrackToastTest : VolumeRig() {
    private val stripPx get() = px(Tok.toastHeight, page.ppu)

    private fun shows() = toastOf.visible(now())

    private fun next() {
        runBlocking { fake.player.next() }
        apply()
        frame()
    }

    private fun bottomTap() = tap(page.widthPx / 2f, page.heightPx - stripPx / 2f)

    private fun stripBand(): IntArray {
        apply()
        val v = rule.activity.findViewById<View>(android.R.id.content)
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(Canvas(b)) }
        val w = b.width / 2
        return IntArray(w * stripPx).also { b.getPixels(it, 0, w, 0, page.heightPx - stripPx, w, stripPx) }
    }

    private fun push(s: Screen, kind: MoveKind) {
        rule.runOnUiThread {
            stack.push(s, kind)
            Snapshot.sendApplyNotifications()
        }
        settle()
        until("premise: the push lands") { stack.phase == Phase.Rest }
        settle()
    }

    private fun tapIntoKept(above: Int) {
        val np = stack.pages.single(::isNp)
        frames(TOAST_IN)
        assertTrue("premise: the track toast shows", shows() && toastOf.isTrack)
        bottomTap()
        frame()
        assertEquals("the toast tap runs a T7", MoveKind.T7, stack.turn?.kind)
        assertSame("into the kept now playing", np, stack.turn?.keep)
        var n = 0
        while (stack.phase != Phase.Rest) {
            frame()
            assertTrue("the T7 lands with no wait past its legs", ++n < LAND_FRAMES)
        }
        assertFalse("the handle is done at once, so nothing holds the gate", stack.armed)
        assertEquals("the $above pages above now playing go at the land", listOf(np), stack.pages.toList())
    }

    @Test
    fun aTrackChangeOnTheHubShowsATrackToastWithTheQueueRowsLines() {
        launcher()
        playing()
        hubSongs()
        assertFalse("premise: no toast", shows())
        next()
        until("the track toast shows") { shows() }
        assertTrue(toastOf.isTrack)
        val row = runBlocking { fake.library.view().page(Listing.Queue, 2, 1).rows.single() }
        assertEquals(row.sub, toastOf.artist)
        assertEquals(row.title, toastOf.title)
    }

    @Test
    fun noTrackToastOnNowPlaying() {
        launcher()
        playing()
        toNp()
        next()
        settle()
        assertFalse("no track toast on now playing", shows())
    }

    @Test
    fun noTrackToastAtARestore() {
        runBlocking { fake.player.play(songs(3), 1, 0) }
        launcher()
        settle()
        assertTrue("premise: the restored track is shown", models().music.np.shown.track != null)
        assertFalse("no track toast at a restore", shows())
    }

    @Test
    fun underTheHudTheToastIsNotDrawnAndShowsOnceTheHudGoesWhileItHolds() {
        launcher()
        playing(SONGS)
        hubSongs()
        press()
        until("the key opens the hud") { up() }
        frames(OPEN_MS)
        next()
        until("the toast's timer runs under the hud") { shows() }
        frames(CROSS_MS)
        assertTrue("premise: the hud still rests over the strip", up())
        val held = stripBand()
        var n = 0
        while (shows()) {
            assertTrue("premise: key presses keep the hud up until the toast ends", up() && ++n < HOLD_PRESSES)
            press()
            frames(HOLD_MS)
        }
        assertTrue("premise: the hud still rests over the strip", up())
        assertArrayEquals("the toast draws nothing under the hud's scrim", stripBand(), held)
        press()
        next()
        until("premise: the next track's toast runs under the hud") { shows() }
        frames(TOAST_IN)
        assertTrue("premise: the hud still rests over the strip", up())
        bottomTap()
        frame()
        assertTrue("the hud takes the tap on the hidden strip", stack.pages.none(::isNp))
        until("the hud goes") { stack.overlay == null }
        assertTrue("premise: the toast still holds", shows())
        bottomTap()
        until("the toast tap opens now playing") { stack.phase == Phase.Rest && stack.top?.let(::isNp) == true }
    }

    @Test
    fun aToastTapRunsAT7IntoTheKeptNowPlayingRightUnderTheTop() {
        launcher()
        playing()
        toNp()
        push(Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub)), MoveKind.T2)
        next()
        until("the track toast shows") { shows() }
        tapIntoKept(1)
    }

    @Test
    fun aToastTapRunsAT7IntoTheKeptNowPlayingUnderThreePages() {
        launcher()
        playing()
        toNp()
        push(Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub)), MoveKind.T2)
        push(Screen.Settings(stack.entry()), MoveKind.T3)
        push(Screen.Music(MusicEntry(stack.entry(), MusicPage.Queue)), MoveKind.T3)
        assertEquals("premise: three pages above now playing", 4, stack.pages.size)
        next()
        until("the track toast shows") { shows() }
        tapIntoKept(3)
    }

    @Test
    fun withNoKeptNowPlayingTheToastTapOpensNowPlaying() {
        launcher()
        playing()
        hubSongs()
        next()
        until("the track toast shows") { shows() }
        frames(TOAST_IN)
        bottomTap()
        until("the toast tap opens now playing") { stack.phase == Phase.Rest && stack.top?.let(::isNp) == true }
        assertEquals(1, stack.pages.count(::isNp))
    }

    @Test
    fun theFavoritesAddToastTakesNoTap() {
        launcher()
        playing()
        hubSongs()
        toNp()
        val g = NpLayout(np)
        tap(np.left - page.left + g.ringCx(HEART).toFloat(), px(g.ringYU, np.stdPpu).toFloat())
        until("the heart shows its toast") { shows() }
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        until("premise: back on the hub") { stack.phase == Phase.Rest && stack.top?.let(::isNp) == false }
        assertTrue("premise: the add toast still shows", shows())
        tap(page.widthPx / 2f, stripPx / 2f)
        settle()
        assertTrue("the add toast takes no tap", stack.pages.none(::isNp))
        assertNull("and opens nothing", stack.turn)
    }

    companion object {
        const val OPEN_MS = 400L
        const val TOAST_IN = 200L
        const val CROSS_MS = 400L
        const val HOLD_MS = 1000L
        const val HOLD_PRESSES = 8
        const val SONGS = 4
        const val LAND_FRAMES = 60
        const val HEART = 2
    }
}
