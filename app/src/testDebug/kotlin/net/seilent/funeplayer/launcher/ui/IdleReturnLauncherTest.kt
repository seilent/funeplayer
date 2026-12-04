package net.seilent.funeplayer.launcher.ui

import androidx.compose.runtime.snapshots.Snapshot
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.screens.host.IdleClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class IdleReturnLauncherTest : VolumeRig() {
    private val returnMs = (Tok.settings_npReturn * MS_PER_S).toLong()

    @Test
    fun theDrawer20sPastItsLastInputOpensNowPlaying() {
        val clock = IdleClock(now()).also { it.resumed(true, now()) }
        launcher(apps = APPS, idle = clock)
        playing()
        rule.runOnUiThread {
            stack.push(Screen.Drawer, MoveKind.T2)
            Snapshot.sendApplyNotifications()
        }
        settle()
        until("premise: the drawer lands") { stack.phase == Phase.Rest }
        assertEquals("premise: the drawer is the top", Screen.Drawer, stack.top)
        val from = now()
        clock.stamp(from)
        frames(returnMs - EARLY_MS)
        assertEquals("no return before 20 s", Screen.Drawer, stack.top)
        until("the drawer opens now playing 20 s past its last input") { stack.phase == Phase.Rest && stack.top?.let(::isNp) == true }
        assertTrue("the return is taken within $WINDOW_MS ms of 20 s", clock.returned - from in returnMs..returnMs + WINDOW_MS)
    }

    companion object {
        const val APPS = 3
        const val EARLY_MS = 32L
        const val WINDOW_MS = 50L
        const val MS_PER_S = 1000f
    }
}
