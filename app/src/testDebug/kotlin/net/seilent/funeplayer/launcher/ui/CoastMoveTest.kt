package net.seilent.funeplayer.launcher.ui

import android.view.ViewConfiguration
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.stack.Phase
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
@Config(sdk = [35], qualifiers = "w400dp-h800dp-440dpi")
class CoastMoveTest {
    private val rig = CoastRig()

    @get:Rule
    val rule = rig.rule

    @Test
    fun aBackInsideAFastCoastStartsT4hWithTheListHeldWhereTheMoveStarts() {
        rig.launcher()
        rig.openDrawer()
        rig.flick(FAST)
        val at = rig.release()
        rig.until(at + BACK_MS)
        assertTrue(rig.drawer.scroll.flinging)
        rig.back()
        rig.firstMoveFrame()
        assertEquals(MoveKind.T4h, rig.stack.turn?.kind)
        val held = rig.drawer.px
        assertFalse(rig.drawer.scroll.flinging)
        assertFalse(rig.drawer.moving)
        while (rig.stack.phase != Phase.Rest) {
            rig.frame()
            assertEquals(held, rig.drawer.px)
            assertFalse(rig.drawer.moving)
        }
        assertTrue(rig.stack.pages.isEmpty())
        rig.until(at + COAST_MS)
        assertEquals(held, rig.drawer.px)
    }

    @Test
    fun aDrawerReopenedInsideACappedCoastStartsAtRowZeroAndStaysThere() {
        rig.launcher()
        rig.openDrawer()
        val cap = ViewConfiguration.get(RuntimeEnvironment.getApplication()).scaledMaximumFlingVelocity.toFloat()
        assertEquals(CAP, cap, 0f)
        rig.flick(OVER_CAP, steps = OVER_CAP_STEPS)
        val at = rig.release()
        assertEquals(cap, rig.drawer.scroll.v, 0f)
        rig.back()
        rig.firstMoveFrame()
        while (rig.stack.phase != Phase.Rest) rig.frame()
        assertNull(rig.stack.top)
        assertTrue(rig.now < at + CAPPED_MS)
        rule.runOnUiThread { rig.open(true) }
        rig.apply()
        assertEquals(0, rig.drawer.px)
        rig.firstMoveFrame()
        while (rig.stack.phase != Phase.Rest) {
            rig.frame()
            assertEquals(0, rig.drawer.px)
        }
        assertEquals(Screen.Drawer, rig.stack.top)
        while (rig.now < at + CAPPED_MS + TAIL_MS) {
            rig.frame()
            assertEquals(0, rig.drawer.px)
            assertFalse(rig.drawer.moving)
        }
    }

    companion object {
        private const val FAST = 5043f
        private const val BACK_MS = 300L
        private const val COAST_MS = 1000L
        private const val OVER_CAP = 30000f
        private const val OVER_CAP_STEPS = 5
        private const val CAP = 22000f
        private const val CAPPED_MS = 2566L
        private const val TAIL_MS = 200L
    }
}
