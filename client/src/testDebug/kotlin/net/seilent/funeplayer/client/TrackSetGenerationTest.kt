package net.seilent.funeplayer.client

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.api.Expired
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.api.TrackSet
import net.seilent.funeplayer.engine.ArtFile
import net.seilent.funeplayer.engine.FuneEngine
import net.seilent.funeplayer.engine.Native
import net.seilent.funeplayer.engine.NativeEvent
import net.seilent.funeplayer.wire.Answer
import net.seilent.funeplayer.wire.Call
import net.seilent.funeplayer.wire.Item
import net.seilent.funeplayer.wire.Query
import net.seilent.funeplayer.wire.Reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TrackSetGenerationTest {
    private class Taker : Native {
        val posted = CopyOnWriteArrayList<Call>()

        @Volatile
        var sink: (NativeEvent) -> Unit = {}

        override fun listen(sink: (NativeEvent) -> Unit) {
            this.sink = sink
        }

        override fun post(id: Long, call: Call) {
            posted += call
            sink(NativeEvent.Done(id, Reply.Id(1)))
        }

        override fun duck(on: Boolean) = Unit

        override fun state() = PlayerState()

        override fun items(): List<Item> = listOf(Item.Generation(1, true))

        override fun query(generation: Long, query: Query): Answer = throw IllegalArgumentException(query.toString())

        override fun art(generation: Long, ref: ArtRef, maxSide: Int): ArtFile? = null
    }

    @Test
    fun aListedTrackSetTakesTheNativeGenerationAndExpiresPastTheLease() = runTest {
        val native = Taker()
        val run = StandardTestDispatcher(testScheduler)
        val engine = FuneEngine(native, backgroundScope, clock(), run, run, LEASE, START)
        val rig = connect(engine, Remote(engine.binder))
        val g = rig.client.library.generation.value
        assertEquals(START shl 32 or 1, g)
        val listed = TrackSet.Listed(Listing.AlbumTracks(ALBUM), g)
        val local = TrackSet.Listed(Listing.AlbumTracks(ALBUM), 1)
        rig.client.playlists.create(listed)
        rig.client.playlists.add(LIST, listed)
        rig.client.favorites.add(listed)
        assertEquals(listOf(Call.CreatePlaylist(local), Call.PlaylistAdd(LIST, local), Call.FavoritesAdd(local)), native.posted)
        native.sink(NativeEvent.Change(Item.Generation(2, true)))
        runCurrent()
        advanceTimeBy(LEASE)
        native.posted.clear()
        assertTrue(runCatching { rig.client.playlists.create(listed) }.exceptionOrNull() is Expired)
        assertTrue(runCatching { rig.client.playlists.add(LIST, listed) }.exceptionOrNull() is Expired)
        assertTrue(runCatching { rig.client.favorites.add(listed) }.exceptionOrNull() is Expired)
        assertTrue(native.posted.toString(), native.posted.isEmpty())
        val ids = TrackSet.Ids(listOf(ALBUM))
        rig.client.playlists.create(ids)
        assertEquals(listOf(Call.CreatePlaylist(ids)), native.posted)
    }

    private companion object {
        const val START = 1L
        const val ALBUM = 4L
        const val LIST = 9L
    }
}
