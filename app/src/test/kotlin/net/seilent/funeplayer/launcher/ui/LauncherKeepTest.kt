package net.seilent.funeplayer.launcher.ui

import kotlinx.coroutines.runBlocking
import net.seilent.funekit.fake.FakeSet
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.hub.HUB_SONGS
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funeplayer.frozenFake
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherKeepTest {
    private val fake = frozenFake(FakeSet.Demo)

    @Test
    fun aSecondHubEntryOfTheLauncherModelsKeepsTheSongsScrollAndFocus() = runBlocking {
        val models = LauncherModels()
        val first = models.pages.enter(0L, MusicPage.Hub) as HubModel
        val v = fake.library.view()
        first.load(v, HUB_SONGS)
        val songs = first.panes[HUB_SONGS]
        songs.track.resize(PITCH, VIEW)
        songs.track.count(songs.map!!.count, 0)
        songs.track.at(Q)
        songs.setFocus(ROW, 0, 0L, false)
        models.pages.drop(0L)
        val second = models.pages.enter(1L, MusicPage.Hub) as HubModel
        assertTrue(second !== first)
        assertEquals(Q, second.panes[HUB_SONGS].track.q)
        assertEquals(ROW, second.panes[HUB_SONGS].focus.row)
    }

    companion object {
        private const val PITCH = 120
        private const val VIEW = 920
        private const val Q = 600
        private const val ROW = 6
    }
}
