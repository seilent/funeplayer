package net.seilent.funeplayer.launcher.ui

import androidx.compose.runtime.saveable.SaverScope
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Row
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.host.musicEntry
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.PageId
import net.seilent.funekit.screens.music.PageModel
import net.seilent.funekit.screens.music.PageModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LauncherPushTest {
    private class Cells(e: Long, p: PageId) : PageModel(e, p) {
        var shown = setOf<Long>()

        override fun cell(album: Long): Boolean = album in shown
    }

    private val models = PageModels { e, p -> Cells(e, p) }
    private val covered = Row(ALBUM, Kind.Album, "Cobalt Rooms", "", ArtRef.Cover(TRACK, "cover.jpg"))

    @Test
    fun aMusicEntryCarriesItsSourceRowAndHeadThroughTheSaver() {
        val hub = MusicEntry(UNDER, MusicPage.Hub)
        models.enter(UNDER, hub.page)
        val e = musicEntry(ENTRY, MusicPage.Album(ALBUM), MoveKind.T3m, hub, models, ROW, covered)
        assertEquals(ROW, e.from?.row)
        assertEquals(covered, e.head)
        assertEquals(true, e.tile)
        val none = musicEntry(ENTRY, MusicPage.Album(ALBUM), MoveKind.T3, null, models)
        assertNull(none.from)
        val full = covered.copy(art = ArtRef.Embedded(TRACK, OFFSET, LENGTH), no = 2, durationMs = DURATION, year = YEAR, album = "Cobalt Rooms", count = 2, count2 = 1, writable = true)
        val saved = SavedStack(ENTRY, listOf(SavedPage(Screen.Music(hub)), SavedPage(Screen.Music(e.copy(head = full)), 1, null, listOf(2, 600f)), SavedPage(Screen.Music(none))))
        val keep = StackKeep(saved)
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        val raw = with(StackSaver) { scope.save(keep) }!!
        val back = StackSaver.restore(raw)!!.restored!!
        val m = back.pages[1].screen as Screen.Music
        assertEquals(full, m.music.head)
        assertEquals(e.from, m.music.from)
        assertEquals(listOf(2, 600f), back.pages[1].state)
        assertNull((back.pages[2].screen as Screen.Music).music.head)
    }

    companion object {
        private const val ENTRY = 4L
        private const val UNDER = 3L
        private const val ALBUM = 20L
        private const val TRACK = 77L
        private const val ROW = 3
        private const val OFFSET = 128L
        private const val LENGTH = 4096L
        private const val DURATION = 181_000L
        private const val YEAR = 2004
    }
}
