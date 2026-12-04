package net.seilent.funeplayer.launcher.ui

import net.seilent.funekit.kit.motion.MoveEnds
import net.seilent.funekit.kit.motion.MoveForms
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.motion.Overlay
import net.seilent.funekit.kit.stack.PageKind
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.host.Shown
import net.seilent.funekit.screens.host.displayLead
import net.seilent.funekit.screens.music.MusicPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LayersShownTest {
    private val jump = Overlay(OverKind.Jump)
    private val stack = PageStack<Screen>(MoveForms(), { PageKind.Plain }) { MoveEnds() }
    private var t = 0L

    private val live = mapOf<Screen, Shown>(Screen.Drawer to Shown(visible = true, frozen = false))
    private val hidden = mapOf<Screen, Shown>(Screen.Drawer to Shown(visible = false, frozen = true))
    private val home = Layers(pages = emptyMap(), painter = false, grid = false)
    private val drawer = Layers(pages = live, painter = false, grid = false)
    private val move = Layers(pages = hidden, painter = true, grid = false)
    private val gridMoving = Layers(pages = live, painter = false, grid = true)
    private val gridSettled = Layers(pages = hidden, painter = false, grid = true)

    private fun shown(): Layers {
        val o = stack.overlay
        return layersShown(stack.phase, stack.top, stack.turn, o === jump, stack.jumpSettled, o?.kind)
    }

    private fun frame() {
        t += 16L
        stack.frame(t)
    }

    private fun moveTo(want: Layers) {
        frame()
        var frames = 0
        while (stack.moving) {
            assertEquals(move, shown())
            frames++
            frame()
        }
        assertTrue("move frames $frames", frames > 0)
        assertEquals(want, shown())
    }

    private fun overlayFrames(want: Layers) {
        frame()
        var frames = 0
        while (stack.moving) {
            assertEquals(want, shown())
            frames++
            frame()
        }
        assertTrue("overlay frames $frames", frames > 0)
    }

    private fun openDrawer(kind: MoveKind) {
        stack.push(Screen.Drawer, kind)
        moveTo(drawer)
    }

    @Test
    fun homeAtRestShowsNoPageAndNoPainter() {
        frame()
        assertEquals(home, shown())
    }

    @Test
    fun everyMoveFrameShowsThePainterAlone() {
        openDrawer(MoveKind.T2)
        stack.pop(MoveKind.T4h)
        moveTo(home)
        openDrawer(MoveKind.T2w)
        stack.pop(MoveKind.T4n)
        moveTo(home)
    }

    @Test
    fun theJumpGridShowsTheDrawerWhileItMovesAndItselfAloneOnceSettled() {
        openDrawer(MoveKind.T2)
        stack.open(jump)
        overlayFrames(gridMoving)
        assertTrue(stack.jumpSettled)
        assertEquals(gridSettled, shown())
        stack.close()
        overlayFrames(gridMoving)
        assertEquals(drawer, shown())
    }

    @Test
    fun aWarmHomeFromASettledGridMovesAndTheReopenedDrawerIsUnsettled() {
        openDrawer(MoveKind.T2)
        stack.open(jump)
        overlayFrames(gridMoving)
        assertEquals(gridSettled, shown())
        stack.home(MoveKind.T4n)
        moveTo(home)
        openDrawer(MoveKind.T2)
        assertFalse(stack.jumpSettled)
        assertEquals(drawer, shown())
    }

    @Test
    fun thePageFadesOutUnderTheOpeningJumpGridAndBackUnderItsClose() {
        openDrawer(MoveKind.T2)
        stack.open(jump)
        frame()
        val out = mutableListOf<Float>()
        while (!stack.jumpSettled) {
            out += jumpPage(stack, jump)
            frame()
        }
        assertTrue("the page fades out: $out", out.zipWithNext().all { (a, b) -> b <= a } && out.last() < out.first())
        assertEquals("a settled grid hides the page, the layer reads whole", 1f, jumpPage(stack, jump), 0f)
        stack.close()
        frame()
        val back = mutableListOf<Float>()
        while (stack.overlay != null) {
            back += jumpPage(stack, jump)
            frame()
        }
        assertTrue("the page comes back: $back", back.zipWithNext().all { (a, b) -> b >= a } && back.last() > back.first())
        assertEquals(1f, jumpPage(stack, jump), 0f)
    }

    @Test
    fun theJumpLeadIsOneDisplayPeriod() {
        assertEquals(17L, displayLead(60f))
        assertEquals(8L, displayLead(120f))
        assertEquals(17L, displayLead(null))
        assertEquals(17L, displayLead(0f))
    }

    private fun music(page: MusicPage) = Screen.Music(MusicEntry(stack.entry(), page))

    private fun settle(at: Long) {
        while (t < at) frame()
    }

    @Test
    fun aMusicPushShowsBothPagesHiddenAndFrozenWhileItMovesAndTheTopAloneAtRest() {
        val hub = music(MusicPage.Hub)
        stack.push(hub, MoveKind.T2)
        frame()
        assertEquals(mapOf<Screen, Shown>(hub to Shown(visible = false, frozen = true)), shown().pages)
        while (stack.moving) frame()
        assertEquals(mapOf<Screen, Shown>(hub to Shown(visible = true, frozen = false)), shown().pages)
        val album = music(MusicPage.Album(5))
        stack.push(album, MoveKind.T3)
        frame()
        assertEquals(mapOf<Screen, Shown>(hub to Shown(visible = false, frozen = true), album to Shown(visible = false, frozen = true)), shown().pages)
        assertTrue(shown().painter)
        while (stack.moving) frame()
        assertEquals(mapOf<Screen, Shown>(album to Shown(visible = true, frozen = false)), shown().pages)
    }

    @Test
    fun aMusicPageUnderASheetOrADialogIsShownAndFrozen() {
        val hub = music(MusicPage.Hub)
        stack.push(hub, MoveKind.T2)
        frame()
        while (stack.moving) frame()
        for (kind in listOf(OverKind.Sheet, OverKind.Dlg)) {
            stack.open(Overlay(kind))
            frame()
            assertEquals(mapOf<Screen, Shown>(hub to Shown(visible = true, frozen = true)), shown().pages)
            assertTrue(shown().menu)
            assertFalse(shown().painter)
            settle(t + requireNotNull(stack.overlay).dur())
            assertEquals(mapOf<Screen, Shown>(hub to Shown(visible = true, frozen = true)), shown().pages)
            stack.close()
            frame()
            while (stack.overlay != null) frame()
            assertEquals(mapOf<Screen, Shown>(hub to Shown(visible = true, frozen = false)), shown().pages)
            assertFalse(shown().menu)
        }
    }

    @Test
    fun theJumpGridOpeningOverAMusicPageLeavesItLive() {
        val hub = music(MusicPage.Hub)
        stack.push(hub, MoveKind.T2)
        frame()
        while (stack.moving) frame()
        stack.open(jump)
        frame()
        assertEquals(mapOf<Screen, Shown>(hub to Shown(visible = true, frozen = false)), shown().pages)
        assertFalse(shown().menu)
        while (stack.moving) frame()
        assertEquals(mapOf<Screen, Shown>(hub to Shown(visible = false, frozen = true)), shown().pages)
    }
}
