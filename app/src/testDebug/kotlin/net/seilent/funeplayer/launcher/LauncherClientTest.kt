package net.seilent.funeplayer.launcher

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import net.seilent.funekit.kit.quickplay.QpItem
import net.seilent.funekit.kit.quickplay.QpKind
import net.seilent.funekit.api.Disconnected
import net.seilent.funekit.api.Expired
import net.seilent.funekit.api.FailFast
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funeplayer.client.FuneClient
import net.seilent.funeplayer.client.connect
import net.seilent.funeplayer.client.startCold
import net.seilent.funeplayer.client.startPlayer
import net.seilent.funekit.fake.FakeSet
import net.seilent.funekit.screens.host.ApiQuickplay
import net.seilent.funekit.screens.music.HUB_ALBUMS
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.hub.HUB_FOLDERS
import net.seilent.funekit.screens.music.hub.HUB_SONGS
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funekit.screens.music.hub.hubLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LauncherClientTest {
    private fun quickplay(c: FuneClient) = ApiQuickplay(c.library, c.player, c.quickplay)

    private fun music(c: FuneClient) = MusicSource(c.library, c.player, c.quickplay, c.favorites, c.playlists, c.lyrics)

    @Test
    fun quickplayWaitsThenLoadsTheSeededPins() = runTest {
        val side = startCold(FakeSet.Demo, 1)
        val rig = connect(side)
        val src = quickplay(rig.client)
        assertFalse(src.ready.first())
        val n = rig.io.dispatches.get()
        val load = async { src.load(TILES) }
        runCurrent()
        assertFalse(load.isCompleted)
        assertEquals(n, rig.io.dispatches.get())
        checkNotNull(side.cold).load()
        runCurrent()
        assertTrue(src.ready.first())
        assertEquals(DEMO_PINS, load.await().pins.size)
    }

    @Test
    fun aPlayerRestartKeepsQuickplayAndReloadsOnTheNewStart() = runTest {
        val one = startPlayer(FakeSet.Demo, 1)
        val rig = connect(one)
        val src = quickplay(rig.client)
        val seen = mutableListOf<Any>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { src.changes.collect { seen += it } }
        val first = src.load(TILES)
        val changes = seen.size
        one.die()
        val two = startCold(FakeSet.Demo, 2)
        connect(rig, two)
        assertTrue(src.ready.first())
        assertEquals(changes, seen.size)
        assertEquals(first.generation, rig.client.library.generation.value)
        checkNotNull(two.cold).load()
        runCurrent()
        assertEquals(changes + 1, seen.size)
        val again = src.load(TILES)
        assertEquals(2L, again.generation ushr START_BITS)
        assertEquals(first.pins.map { it.id }, again.pins.map { it.id })
    }

    @Test
    fun anArtistTapDuringARestartIsDropped() = runTest {
        val one = startPlayer(FakeSet.Demo, 1)
        val rig = connect(one)
        val src = quickplay(rig.client)
        val artist = rig.client.library.view().page(Listing.Artists, 0, 1).rows.single()
        one.die()
        val two = startCold(FakeSet.Demo, 2)
        connect(rig, two)
        val tap = runCatching { withContext(FailFast) { src.play(QpItem(QpKind.Artist, artist.id, artist.title, artist.art)) } }
        assertTrue(tap.exceptionOrNull() is Disconnected)
        checkNotNull(two.cold).load()
        runCurrent()
        assertNull(two.fake.player.state.value.track)
    }

    @Test
    fun aHubPaneKeepsItsRowAcrossARestart() = runTest {
        val one = startPlayer(FakeSet.Demo, 1)
        val rig = connect(one)
        val c = rig.client
        val m = HubModel(0L)
        val v = c.library.view()
        m.select(HUB_SONGS)
        m.load(v, HUB_SONGS)
        val songs = m.panes[HUB_SONGS]
        songs.track.resize(PITCH, VIEW)
        val map = checkNotNull(songs.map)
        songs.track.count(map.count, 0)
        m.show(v, HUB_SONGS, ROW, ROW + AHEAD)
        val row = (ROW until map.count).first { songs.row(songs.cell(it, 0)) != null }
        songs.track.toRow(row)
        songs.setFocus(row, 0, 0L, false)
        val id = songs.row(songs.cell(row, 0))?.id
        m.load(v, HUB_FOLDERS)
        val folders = m.panes[HUB_FOLDERS]
        val folder = checkNotNull(folders.whole).first { it.kind == Kind.Folder }
        m.enter(folder.id, folder.title)
        m.load(v, HUB_FOLDERS)
        m.songs = v.page(Listing.Songs, 0, 0).total
        m.generation = c.library.generation.value
        val g = m.generation
        assertTrue(id != null)

        one.die()
        val two = startCold(FakeSet.Demo, 2)
        connect(rig, two)
        assertEquals(g, c.library.generation.value)
        assertEquals(g, songs.gen)
        assertEquals("", hubLine(HUB_ALBUMS, m.scanning, m.found, m.songs, m.panes[HUB_ALBUMS].map?.count ?: 0, c.library.generation.value))
        val before = songs.paging.window
        val far = map.count - AHEAD
        val stale = async { runCatching { m.show(c.library.view(songs.gen), HUB_SONGS, far, far + AHEAD) } }
        runCurrent()
        assertFalse(stale.isCompleted)
        assertSame(before, songs.paging.window)

        checkNotNull(two.cold).load()
        runCurrent()
        assertTrue(stale.await().exceptionOrNull() is Expired)
        assertSame(before, songs.paging.window)
        assertEquals(g, songs.gen)
        val now = c.library.generation.value
        assertEquals(2L, now ushr START_BITS)
        val nv = c.library.view()
        assertEquals(row, songs.track.first)
        assertEquals(row, m.migrate(nv, HUB_SONGS, PPU)?.row)
        assertEquals(id, songs.row(songs.cell(row, 0))?.id)
        assertEquals(now, songs.gen)
        m.migrate(nv, HUB_FOLDERS, PPU)
        assertEquals(folder.id, m.folder)
        assertEquals(listOf(folder.title), m.path)
        assertEquals(Listing.Folder(folder.id), folders.listing)
        assertEquals(now, folders.gen)
    }

    @Test
    fun theHubPaneLoadsThroughTheClient() = runTest {
        val side = startPlayer(FakeSet.Demo, 1)
        val rig = connect(side)
        val m = HubModel(0L)
        val v = music(rig.client).library.view()
        m.load(v, HUB_ALBUMS)
        m.show(v, HUB_ALBUMS, 0, SHOWN)
        val f = side.fake.library.view()
        assertTrue(f.sections(Listing.Albums).contentEquals(checkNotNull(m.panes[HUB_ALBUMS].sections)))
        val w = checkNotNull(m.panes[HUB_ALBUMS].paging.window)
        assertEquals(f.page(Listing.Albums, w.offset, w.rows.size).rows, w.rows)
    }

    private companion object {
        const val TILES = 8
        const val DEMO_PINS = 4
        const val START_BITS = 32
        const val PITCH = 55
        const val VIEW = 222
        const val ROW = 20
        const val SHOWN = 4
        const val AHEAD = 40
        const val PPU = 3f
    }
}
