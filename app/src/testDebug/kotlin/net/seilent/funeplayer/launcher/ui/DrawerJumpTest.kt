package net.seilent.funeplayer.launcher.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import net.seilent.funekit.kept
import net.seilent.funekit.kit.Jump
import net.seilent.funekit.kit.JumpCells
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.stack.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-440dpi")
class DrawerJumpTest {
    private val rig = CoastRig(apps = APPS) { "${'A' + it % LETTERS}pp$it" }

    @get:Rule
    val rule = rig.rule

    private fun tap(x: Float, y: Float) {
        rig.syncClock()
        rule.onRoot().performTouchInput {
            down(Offset(x, y))
            up()
        }
        rig.settle()
    }

    @Test
    fun aJumpGridLetterPickThroughTheLauncherScrollsTheDrawerToItsDivider() {
        rig.launcher()
        rig.openDrawer()
        tap(rig.page.widthPx / 2f, rig.geo.top + rig.geo.pitch / 2f)
        assertEquals("premise: the divider tap opens the jump grid", OverKind.Jump, rig.stack.overlay?.kind)
        val divider = rig.rows.indexOfLast { it.app == null }
        val slot = Jump.slotOf(rig.rows[divider].letter)
        assertTrue("premise: the last letter sits in the grid's first row", slot < Jump.cols)
        val c = JumpCells(rig.page.kept()).at(slot, 0f)
        tap((c.x0 + c.x1) / 2f, (c.y0 + c.y1) / 2f)
        assertEquals("premise: the tap presses the letter's cell", rig.rows[divider].letter, rig.state.jump.focus)
        assertNull("the pick closes the grid", rig.stack.overlay)
        assertEquals(Phase.Rest, rig.stack.phase)
        assertEquals("the pick lands the drawer on its divider", divider, rig.drawer.state.firstVisibleItemIndex)
    }

    companion object {
        const val APPS = 60
        const val LETTERS = 2
    }
}
