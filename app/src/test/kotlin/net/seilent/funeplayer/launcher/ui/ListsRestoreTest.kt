package net.seilent.funeplayer.launcher.ui

import androidx.compose.runtime.saveable.SaverScope
import net.seilent.funekit.kit.motion.MoveEnds
import net.seilent.funekit.kit.motion.MoveForms
import net.seilent.funekit.kit.stack.PageKind
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.Row
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.PageModels
import net.seilent.funekit.screens.music.lists.HistoryModel
import net.seilent.funekit.screens.music.lists.ListViewModel
import net.seilent.funekit.screens.music.lists.PlaylistsModel
import net.seilent.funeplayer.ui.pageModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ListsRestoreTest {
    private fun stack() = PageStack<Screen>(MoveForms(), { PageKind.Plain }) { MoveEnds() }

    private val scope = object : SaverScope {
        override fun canBeSaved(value: Any): Boolean = true
    }

    private fun roundTrip(s: PageStack<Screen>, models: PageModels): Pair<PageStack<Screen>, PageModels> {
        val keep = StackKeep(null).also { it.save = { savedStack(s, models) } }
        val saved = with(StackSaver) { scope.save(keep) }!!
        val back = StackSaver.restore(saved)!!
        val fresh = PageModels { e, p -> pageModel(e, p) }
        val t = stack()
        restoreStack(t, back.restored, fresh) {}
        return t to fresh
    }

    @Test
    fun eachPageComesBackAndTheViewKeepsItsTitleFromTheSavedHead() {
        val models = PageModels { e, p -> pageModel(e, p) }
        val s = stack()
        val head = Row(ID, Kind.Playlist, TITLE, "", null, writable = true)
        val pages = listOf(
            Screen.Music(MusicEntry(s.entry(), MusicPage.Playlists)),
            Screen.Music(MusicEntry(s.entry(), MusicPage.ListView(Listing.PlaylistTracks(ID)), head = head)),
            Screen.Music(MusicEntry(s.entry(), MusicPage.History)),
        )
        for (p in pages) {
            s.pages.add(p)
            models.enter(p.entry, p.page)
        }
        val (t, fresh) = roundTrip(s, models)
        assertEquals(pages.map { it.page }, t.pages.map { (it as Screen.Music).page })
        assertTrue(fresh[pages[0].entry] is PlaylistsModel)
        assertTrue(fresh[pages[2].entry] is HistoryModel)
        val v = fresh[pages[1].entry] as ListViewModel
        assertEquals("the view's title comes back from its saved head", TITLE, v.title)
        assertTrue(v.writable)
    }

    private companion object {
        const val ID = 7L
        const val TITLE = "Night Drive"
    }
}
