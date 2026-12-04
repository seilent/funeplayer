package net.seilent.funeplayer.launcher.ui

import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CompletableDeferred
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.screens.music.hub.HUB_SONGS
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
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class VolumeKeyTest : VolumeRig() {
    private fun songY(r: Int): Float = geo.top + r * geo.pitch(HUB_SONGS) + geo.pitch(HUB_SONGS) / 2f

    private fun opensWithAStep(where: String) {
        val before = index()
        press()
        until("a key opens the hud on $where") { up() }
        assertEquals("a key steps on $where", before + 1, index())
        assertEquals(pct(), volHud.percent)
        rule.runOnUiThread { stack.cut() }
        settle()
        assertNull("premise: the hud is dropped", stack.overlay)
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

    @Test
    fun aKeyStepsAndOpensTheHudOnHomeTheDrawerTheHubAndNowPlaying() {
        launcher(apps = APPS)
        setIndex(START)
        playing()
        assertNull("premise: home", stack.top)
        opensWithAStep("home")
        push(Screen.Drawer, MoveKind.T2)
        opensWithAStep("the drawer")
        rule.runOnUiThread { stack.home(MoveKind.T4n) }
        settle()
        until("premise: home again") { stack.phase == Phase.Rest && stack.top == null }
        hubSongs()
        opensWithAStep("the hub")
        toNp()
        opensWithAStep("now playing")
    }

    @Test
    fun aKeyWithTheHudUpShowsItAgainWithNoSecondOverlay() {
        launcher()
        setIndex(START)
        playing()
        toNp()
        press()
        until("a key opens the hud") { up() }
        val o = stack.overlay
        val t0 = now()
        frames(SECOND)
        press()
        frame()
        assertSame("one overlay", o, stack.overlay)
        assertEquals("the number shows the second step", pct(START + 2), volHud.percent)
        while (now() < t0 + goneAfter() + PAST) frame()
        assertTrue("the second key restarted the rest timer", up())
        assertSame(o, stack.overlay)
    }

    @Test
    fun withASheetUpAKeyStepsNothingAndOpensNothing() {
        launcher()
        setIndex(START)
        playing()
        hubSongs()
        sync()
        val d = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, page.widthPx / 2f, songY(ROW), d)
        frames(Tok.input_keyHoldMs.toLong() + HOLD_PAST)
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        send(MotionEvent.ACTION_UP, page.widthPx / 2f, songY(ROW), d)
        settle()
        assertEquals("premise: the hold opens a sheet", OverKind.Sheet, stack.overlay?.kind)
        press()
        settle()
        assertEquals("the key under the sheet steps nothing", START, index())
        assertEquals("the sheet stays", OverKind.Sheet, stack.overlay?.kind)
        assertFalse("no hud opens over the sheet", volHud.visible(now()))
    }

    @Test
    fun muteGoesToAndroid() {
        launcher()
        setIndex(START)
        assertFalse("mute is not consumed", key(KeyEvent.KEYCODE_VOLUME_MUTE))
        key(KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.ACTION_UP)
        settle()
        assertNull("mute opens no hud", stack.overlay)
        assertEquals(START, index())
    }

    @Test
    fun duringAPlayOpenAKeyPassesTheGateAndSteps() {
        launcher()
        setIndex(START)
        playing()
        hubSongs()
        reply = CompletableDeferred()
        tap(page.widthPx / 2f, songY(ROW))
        until("premise: the pick starts T7") { stack.turn?.kind == MoveKind.T7 }
        assertTrue("premise: the play open waits for its reply", stack.armed)
        assertTrue("the gate passes the key to the launcher", key(KeyEvent.KEYCODE_VOLUME_UP))
        key(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_UP)
        frame()
        assertEquals("the key steps during the play open", START + 1, index())
        reply!!.complete(Unit)
        until("the play open lands") { stack.phase == Phase.Rest }
        until("the deferred hud opens at the land") { up() }
    }

    companion object {
        const val APPS = 3
        const val START = 5
        const val SECOND = 1000L
        const val PAST = 100L
        const val ROW = VolumeRig.ITEM_ROW
        const val HOLD_PAST = 100L
    }
}
