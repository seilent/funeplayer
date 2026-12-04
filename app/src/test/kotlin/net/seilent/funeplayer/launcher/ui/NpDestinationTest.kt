package net.seilent.funeplayer.launcher.ui

import net.seilent.funekit.kit.motion.MoveEnds
import net.seilent.funekit.kit.motion.MoveForms
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.stack.PageKind
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.PageModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NpDestinationTest {
    private val keys = homeKeys(false, cover = true)

    private fun stack() = PageStack<Screen>(MoveForms(), { PageKind.Plain }) { MoveEnds() }

    @Test
    fun atRestOnlyNowPlayingOnTopIsTheDestination() {
        val s = stack()
        assertFalse(npDestination(s))
        s.pages.add(Screen.Music(MusicEntry(s.entry(), MusicPage.Hub)))
        assertFalse(npDestination(s))
        s.pages.add(Screen.Music(MusicEntry(s.entry(), MusicPage.NowPlaying)))
        assertTrue(npDestination(s))
    }

    @Test
    fun aRunningT7HasNowPlayingAsItsDestination() {
        val s = stack()
        s.pages.add(Screen.Music(MusicEntry(s.entry(), MusicPage.Hub)))
        s.push(Screen.Music(MusicEntry(s.entry(), MusicPage.NowPlaying)), MoveKind.T7)
        s.frame(STEP)
        assertEquals(Phase.Enter, s.phase)
        assertEquals(MoveKind.T7, s.turn?.kind)
        assertEquals(MusicPage.NowPlaying, (s.turn?.to as Screen.Music).page)
        assertTrue(npDestination(s))
    }

    @Test
    fun aReversedT7HasThePageUnderAsItsDestination() {
        val s = stack()
        s.pages.add(Screen.Music(MusicEntry(s.entry(), MusicPage.Hub)))
        s.push(Screen.Music(MusicEntry(s.entry(), MusicPage.NowPlaying)), MoveKind.T7)
        s.frame(STEP)
        s.back { popKindOf(it, false, keys, PageModels()) }
        s.frame(2 * STEP)
        assertTrue(s.turn?.popping == true)
        assertFalse(npDestination(s))
    }

    @Test
    fun aRunningT8ToHomeIsNotADestination() {
        val s = stack()
        s.pages.add(Screen.Music(MusicEntry(s.entry(), MusicPage.NowPlaying)))
        s.back { MoveKind.T8 }
        s.frame(STEP)
        assertEquals(Phase.Enter, s.phase)
        assertEquals(MoveKind.T8, s.turn?.kind)
        assertNull(s.turn?.to)
        assertFalse(npDestination(s))
    }

    private companion object {
        const val STEP = 16L
    }
}
