package net.seilent.funeplayer.launcher.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.overlay.VolumeHud
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import net.seilent.funekit.api.engine.Output
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.hub.HUB_SONGS
import net.seilent.funeplayer.launcher.Prefs
import net.seilent.funeplayer.ui.settings.Look
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class VolumeLauncherTest : VolumeRig() {
    private val cx = Tok.canvasW / 2

    private fun hudTap(xu: Float, yu: Float) = tap(hx(xu), hy(yu))

    private fun songY(r: Int): Float = geo.top + r * geo.pitch(HUB_SONGS) + geo.pitch(HUB_SONGS) / 2f

    private fun openOnNp() {
        launcher()
        setIndex(START)
        playing()
        toNp()
        artTap()
        until("the art tap opens the hud") { up() }
        frames(OPEN_MS)
    }

    private fun openOnHub(): Screen.Music {
        launcher()
        setIndex(START)
        playing()
        val (screen, _) = hubSongs()
        press()
        until("the key opens the hud") { up() }
        frames(OPEN_MS)
        return screen
    }

    private fun bandReserved() = Prefs.of(rule.activity).write(mapOf(Look.GESTURES to "on"))

    private fun drag(x0: Float, y0: Float, dx: Float, dy: Float, up: Boolean = true, during: () -> Unit = {}): Long {
        sync()
        val d = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, x0, y0, d)
        frame()
        for (i in 1..STEPS) {
            send(MotionEvent.ACTION_MOVE, x0 + dx * i / STEPS, y0 + dy * i / STEPS, d)
            frame()
        }
        during()
        if (up) send(MotionEvent.ACTION_UP, x0 + dx, y0 + dy, d)
        frame()
        return d
    }

    private fun seekMs(): Long = fake.player.state.value.anchor.ms(0L)

    private fun goesOnTheFrameAfterTheHudsLastShownOne() {
        var shown = stack.clock
        until("the overlay goes") {
            val gone = stack.overlay == null
            if (!gone) {
                assertTrue("the overlay stays while the hud shows, ${stack.clock}", volHud.visible(stack.clock))
                shown = stack.clock
            }
            gone
        }
        assertFalse("the overlay goes once the hud no longer shows", volHud.visible(stack.clock))
        assertTrue("the overlay goes on the frame after the hud's last shown one, ${stack.clock - shown}", stack.clock - shown <= FRAME_MS)
    }

    private fun plusTop(): Int {
        val v = rule.activity.findViewById<View>(android.R.id.content)
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(Canvas(b)) }
        val cx = px(np.w, np.ppu) / 2
        val end = px(minOf(np.board.vol_plusY + np.board.vol_ringY, shorter.board.vol_plusY + shorter.board.vol_ringY) / 2, np.ppu)
        return (0 until end).firstOrNull { y -> (cx - COL..cx + COL).any { x -> Color.red(b.getPixel(x, y)) >= WHITE } } ?: -1
    }

    @Test
    fun theArtTapOpensTheHudOnNowPlayingAtRest() {
        launcher()
        setIndex(START)
        playing()
        toNp()
        assertNull("premise: no overlay on now playing", stack.overlay)
        artTap()
        until("the art tap opens the hud") { up() }
        assertEquals(OverKind.Volume, stack.overlay?.kind)
        assertEquals(pct(START), hud()!!.percent)
        assertTrue("the hud holds the playing title", hud()!!.title.isNotEmpty())
    }

    @Test
    fun aKeyDuringT7StepsAndOpensTheHudOnlyOnceTheMoveLands() {
        launcher()
        setIndex(START)
        playing()
        rule.runOnUiThread {
            stack.push(Screen.Music(MusicEntry(stack.entry(), MusicPage.NowPlaying)), MoveKind.T7)
            Snapshot.sendApplyNotifications()
        }
        frame()
        frame()
        assertEquals("premise: T7 runs", MoveKind.T7, stack.turn?.kind)
        press()
        frame()
        assertEquals("the key steps during T7", START + 1, index())
        assertNull("no hud while T7 moves", stack.overlay)
        assertNotEquals("the T7 still runs", Phase.Rest, stack.phase)
        until("T7 lands") { stack.phase == Phase.Rest }
        until("the deferred open runs at the land") { up() }
        assertEquals(OverKind.Volume, stack.overlay?.kind)
    }

    @Test
    fun threeKeyPressesASecondApartKeepTheHudPastTheFirstOpensGoneTimeWithTheSteppedNumber() {
        launcher()
        setIndex(START)
        playing()
        toNp()
        press()
        until("the key opens the hud") { up() }
        val t0 = now()
        frames(SECOND)
        press()
        frames(SECOND)
        press()
        frame()
        assertEquals(START + PRESSES, index())
        while (now() < t0 + goneAfter() + PAST) frame()
        assertTrue("three presses keep the hud past the first open's gone time", up())
        assertEquals(OverKind.Volume, stack.overlay?.kind)
        assertEquals(pct(START + PRESSES), hud()!!.percent)
    }

    @Test
    fun aKeyAtTheTopRevivesAFadingHudAndRestartsItsRestTimerWithTheNumber100() {
        launcher()
        playing()
        toNp()
        setIndex(maxIndex())
        press()
        until("the key opens the hud") { up() }
        val t0 = now()
        while (now() < t0 + Tok.motion_volumeOpenEnd.toLong() + Tok.motion_volumeRestHold.toLong() + FADING) frame()
        assertTrue("premise: the hud fades", hud()!!.rest(now()) < 1f)
        press()
        frame()
        assertEquals("premise: the top does not move", maxIndex(), index())
        while (now() < t0 + goneAfter() + PAST) frame()
        assertTrue("a press at the top revives the hud and restarts its rest timer", up())
        assertEquals(TOP, hud()!!.percent)
    }

    @Test
    fun onUsbAKeyShowsThePercentTheStepCallReturned() {
        launcher()
        setIndex(START)
        playing()
        toNp()
        runBlocking { fake.settings.update(fake.settings.sound.value.copy(output = Output.Usb)) }
        settle()
        assertEquals("premise: a new dac starts at 41 percent", USB_START, fake.settings.sound.value.volumePct)
        press()
        until("the key opens the hud") { up() }
        assertEquals(USB_STEP, fake.settings.sound.value.volumePct)
        assertEquals("the hud shows the call's percent", USB_STEP, hud()!!.percent)
        assertEquals("the owned route leaves Android's stream", START, index())
    }

    @Test
    fun aVerticalDragOnTheHudSetsTheVolume() {
        openOnNp()
        drag(hx(cx), hy(MID_U), 0f, -DRAG_PX)
        frame()
        assertTrue("the drag raised the volume from $START to ${index()}", index() > START)
        assertEquals(pct(), hud()!!.percent)
    }

    @Test
    fun prevRingAndNextReachThePlayer() {
        openOnNp()
        hudTap(cx + Tok.vol_skipX, board.vol_ringY)
        settle()
        assertEquals("next", 2, fake.player.state.value.index)
        hudTap(cx - Tok.vol_skipX, board.vol_ringY)
        settle()
        assertEquals("prev", 1, fake.player.state.value.index)
        val was = fake.player.state.value.playing
        hudTap(cx, board.vol_ringY)
        settle()
        assertNotEquals("the ring toggles", was, fake.player.state.value.playing)
        assertTrue("the hud stays up", up())
    }

    @Test
    fun aSeekDragSeeksAtTheUpOnTheSameTrackOnly() {
        openOnNp()
        runBlocking { fake.player.pause() }
        settle()
        assertEquals("premise: the paused track is at 0", 0L, seekMs())
        drag(hx(cx), hy(board.vol_ringY), SEEK_PX, 0f, up = false)
        assertEquals("no seek before the up", 0L, seekMs())
        send(MotionEvent.ACTION_UP, hx(cx) + SEEK_PX, hy(board.vol_ringY), SystemClock.uptimeMillis())
        settle()
        assertTrue("the seek lands at the up, ${seekMs()}", seekMs() > 0L)
        val track = fake.player.state.value.track
        drag(hx(cx), hy(board.vol_ringY), SEEK_PX, 0f) {
            runBlocking { fake.player.next() }
            settle()
        }
        settle()
        assertNotEquals("premise: the track changed", track, fake.player.state.value.track)
        assertEquals("no seek onto another track", 0L, seekMs())
    }

    @Test
    fun aPendingSeekCommitsAtBackAndAtACut() {
        openOnNp()
        runBlocking { fake.player.pause() }
        settle()
        drag(hx(cx), hy(board.vol_ringY), SEEK_PX, 0f, up = false)
        assertTrue("premise: a seek is pending", hud()!!.pendingSeek() != null)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        send(MotionEvent.ACTION_CANCEL, hx(cx) + SEEK_PX, hy(board.vol_ringY), SystemClock.uptimeMillis())
        settle()
        val atBack = seekMs()
        assertTrue("back commits the pending seek, $atBack", atBack > 0L)
        assertNull("back hid the hud", stack.overlay)
        runBlocking { fake.player.seek(0L) }
        settle()
        artTap()
        until("the art tap opens the hud again") { up() }
        frames(OPEN_MS)
        drag(hx(cx), hy(board.vol_ringY), SEEK_PX, 0f, up = false)
        assertTrue("premise: a seek is pending again", hud()!!.pendingSeek() != null)
        rule.runOnUiThread { stack.cut() }
        settle()
        send(MotionEvent.ACTION_CANCEL, hx(cx) + SEEK_PX, hy(board.vol_ringY), SystemClock.uptimeMillis())
        settle()
        assertTrue("a cut commits the pending seek, ${seekMs()}", seekMs() > 0L)
        assertNull(stack.overlay)
    }

    @Test
    fun exitHidesAndTheOverlayGoesAtTheHudsGoneTime() {
        openOnNp()
        hudTap(Tok.vol_exitX, board.vol_exitY)
        frame()
        assertTrue("exit closes the hud", hud()!!.hiding)
        goesOnTheFrameAfterTheHudsLastShownOne()
        assertTrue("now playing stays", stack.top?.let(::isNp) == true)
    }

    @Test
    fun aRestingHudFadesOutAndTheOverlayGoesAtTheHudsGoneTime() {
        openOnNp()
        assertFalse("premise: the hud rests", volHud.hiding || volHud.closing(now()))
        goesOnTheFrameAfterTheHudsLastShownOne()
        assertTrue("now playing stays", stack.top?.let(::isNp) == true)
    }

    @Test
    fun aResizeUnderARestingHudDrawsItOnTheNewBoardAtOnce() {
        val shift = px(shorter.board.vol_plusY, shorter.ppu) - px(np.board.vol_plusY, np.ppu)
        assertTrue("premise: both scales draw at one ppu, ${np.ppu} and ${shorter.ppu}", np.ppu == shorter.ppu)
        assertTrue("premise: the plus moves with the board, $shift px", abs(shift) >= MIN_SHIFT)
        openOnHub()
        val before = plusTop()
        assertTrue("premise: the plus is drawn, top $before", before >= 0)
        val rev = volHud.revision
        rule.runOnUiThread { npNow = shorter }
        frames(RESIZE_MS)
        assertEquals("premise: the resize changes nothing in the hud", rev, volHud.revision)
        assertFalse("premise: the hud rests", volHud.hiding || volHud.closing(now()))
        val after = plusTop()
        assertTrue("the plus moves with the new board at once, from $before by ${after - before} where $shift", abs(after - before - shift) <= 1)
    }

    @Test
    fun aSongTapUnderTheHudReachesTheHudNotThePage() {
        val screen = openOnHub()
        val track = fake.player.state.value.track
        tap(page.widthPx / 2f, songY(UNDER_ROW))
        settle()
        assertEquals("the song under the hud does not play", track, fake.player.state.value.track)
        assertNull("no play open runs", stack.turn)
        assertNull("a tap off the controls hid the hud", stack.overlay)
        assertEquals(screen, stack.top)
    }

    @Test
    fun aTouchBegunBeforeTheOpenIsNotTheHudsUntilItsUp() {
        launcher()
        setIndex(START)
        playing()
        hubSongs()
        val track = fake.player.state.value.track
        sync()
        val d = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, page.widthPx / 2f, songY(UNDER_ROW), d)
        frame()
        press()
        until("the key opens the hud") { up() }
        send(MotionEvent.ACTION_MOVE, page.widthPx / 2f, songY(UNDER_ROW) - NUDGE_PX, d)
        frame()
        assertFalse("the hud does not own the earlier touch", hud()!!.owns)
        send(MotionEvent.ACTION_UP, page.widthPx / 2f, songY(UNDER_ROW) - NUDGE_PX, d)
        frame()
        assertFalse("the earlier touch's up does not close the hud", hud()!!.hiding)
        assertTrue(up())
        settle()
        assertEquals("the cancelled row does not play", track, fake.player.state.value.track)
    }

    @Test
    fun aDownInTheBottomBandDropsTheHudAndThePageActsOnThatDown() {
        bandReserved()
        openOnHub()
        val x = page.widthPx / 2f
        val y = page.heightPx - BAND_PX
        assertTrue("premise: the down lies in the gesture.bottom band", y / np.ppu >= np.h - Tok.gesture_bottom)
        sync()
        val d = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, x, y, d)
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        send(MotionEvent.ACTION_MOVE, x, y - 1, d)
        until("the down drops the hud") { stack.overlay?.kind != OverKind.Volume }
        assertTrue("premise: GESTURES on reserves the band (funeOS player/ui/app.cpp App::vol_touch :18717, v0.4.5)", models().music.np.bottomBand)
        ShadowSystemClock.advanceBy(Duration.ofMillis(TAP_MS))
        send(MotionEvent.ACTION_UP, x, y, d)
        frame()
        until("the row under the down acts: its song opens now playing or its divider the jump grid") {
            stack.turn?.kind == MoveKind.T7 || stack.top?.let(::isNp) == true || stack.overlay?.kind == OverKind.Jump
        }
    }

    @Test
    fun aFastTapInTheBottomBandDropsTheHudAndThePageActsOnIt() {
        bandReserved()
        openOnHub()
        val x = page.widthPx / 2f
        val y = page.heightPx - BAND_PX
        sync()
        val d = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, x, y, d)
        ShadowSystemClock.advanceBy(Duration.ofMillis(TAP_MS))
        send(MotionEvent.ACTION_UP, x, y, d)
        assertEquals("premise: the up lands before the hud goes", OverKind.Volume, stack.overlay?.kind)
        settle()
        val acted = stack.top?.let(::isNp) == true || stack.overlay?.kind == OverKind.Jump
        assertTrue("the row under the tap acts, overlay ${stack.overlay?.kind}, top ${stack.top}, turn ${stack.turn?.kind}", acted)
    }

    @Test
    fun androidsBackHidesTheHudWithNoPop() {
        launcher()
        setIndex(START)
        playing()
        val (screen, _) = hubSongs()
        press()
        frames(OPEN_MS)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        frame()
        frame()
        assertTrue("back closes the hud", hud()?.hiding != false)
        assertEquals("no pop", screen, stack.top)
        settle()
        assertNull(stack.overlay)
        assertEquals("no pop", screen, stack.top)
    }

    @Test
    fun noOtherOverlayOpensWhileTheHudIsUp() {
        openOnHub()
        sync()
        val d = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, page.widthPx / 2f, songY(UNDER_ROW), d)
        frames(Tok.input_keyHoldMs.toLong() + HOLD_PAST)
        assertEquals("a hold under the hud opens no sheet", OverKind.Volume, stack.overlay?.kind)
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        send(MotionEvent.ACTION_UP, page.widthPx / 2f, songY(UNDER_ROW), d)
        frame()
        assertEquals(OverKind.Volume, stack.overlay?.kind)
    }

    companion object {
        const val START = 5
        const val PRESSES = 3
        const val SECOND = 1000L
        const val PAST = 100L
        const val FADING = 100L
        const val TOP = 100
        const val USB_START = 41
        const val USB_STEP = 42
        const val OPEN_MS = 400L
        const val STEPS = 8
        const val MID_U = 300f
        const val DRAG_PX = 300f
        const val SEEK_PX = 240f
        const val FRAME_MS = 16L
        const val UNDER_ROW = VolumeRig.ITEM_ROW
        const val NUDGE_PX = 4f
        const val BAND_PX = 20f
        const val HOLD_PAST = 100L
        const val COL = 2
        const val WHITE = 200
        const val MIN_SHIFT = 4
        const val RESIZE_MS = 64L
    }
}
