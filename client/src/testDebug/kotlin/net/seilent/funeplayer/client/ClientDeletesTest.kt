package net.seilent.funeplayer.client

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import net.seilent.funekit.api.Busy
import net.seilent.funekit.api.Disconnected
import net.seilent.funekit.api.Expired
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.wire.Call
import net.seilent.funeplayer.wire.DelAnswer
import net.seilent.funeplayer.wire.DeleteOffer
import net.seilent.funeplayer.wire.Fault
import net.seilent.funeplayer.wire.Reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClientDeletesTest {
    @Test
    fun anOfferCrossesAndAnAlbumWithNoneAnswersNull() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val c = connect(side).client
        val g = c.library.generation.value
        assertNull("the made up library offers no album", c.deletes.offer(ALBUM, g))
        side.native.offers = mapOf(ALBUM to DeleteOffer(3, ARTIST), OTHER to DeleteOffer(1, null))
        assertEquals(DeleteOffer(3, ARTIST), c.deletes.offer(ALBUM, g))
        assertEquals(DeleteOffer(1, null), c.deletes.offer(OTHER, g))
        assertNull(c.deletes.offer(NONE, g))
    }

    @Test
    fun anOfferTheEngineExpiresRaisesTheFloor() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val c = connect(side).client
        val g = c.library.generation.value
        side.native.offers = mapOf(ALBUM to DeleteOffer(3, ARTIST))
        val e = runCatching { c.deletes.offer(ALBUM, g + AHEAD) }.exceptionOrNull()
        assertTrue("$e", e is Expired && e.generation == g + AHEAD)
        assertEquals(g + AHEAD + 1, c.library.view().generation)
    }

    @Test
    fun aDeletingAnswerCrossesForASongAndAnAlbum() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val c = connect(side).client
        val g = c.library.generation.value
        assertFalse("the made up library deletes nothing", c.deletes.deleting(Kind.Album, ALBUM, g))
        side.native.deleting = setOf(Kind.Album to ALBUM, Kind.Song to SONG)
        assertTrue(c.deletes.deleting(Kind.Album, ALBUM, g))
        assertTrue(c.deletes.deleting(Kind.Song, SONG, g))
        assertFalse("the kind crosses with the id", c.deletes.deleting(Kind.Song, ALBUM, g))
        assertFalse(c.deletes.deleting(Kind.Album, OTHER, g))
    }

    @Test
    fun aDeletingTheEngineExpiresRaisesTheFloor() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val c = connect(side).client
        val g = c.library.generation.value
        side.native.deleting = setOf(Kind.Album to ALBUM)
        val e = runCatching { c.deletes.deleting(Kind.Album, ALBUM, g + AHEAD) }.exceptionOrNull()
        assertTrue("$e", e is Expired && e.generation == g + AHEAD)
        assertEquals(g + AHEAD + 1, c.library.view().generation)
    }

    @Test
    fun aBusyDeleteRaisesNoFloor() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val c = connect(side).client
        val g = c.library.generation.value
        side.native.deletes = { Reply.Failed(Fault.Busy, LOADING) }
        val e = runCatching { c.deletes.delete(Kind.Song, SONG, g, 1) }.exceptionOrNull()
        assertTrue("$e", e is Busy && e.text == LOADING)
        val view = c.library.view()
        assertEquals(g, view.generation)
        assertEquals(g, view.page(Listing.Songs, 0, 1).generation)
    }

    @Test
    fun eachAnswerCrossesWithItsKeptCountAndTheCallCarriesItsFields() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val c = connect(side).client
        val g = c.library.generation.value
        assertEquals("the made up library refuses every delete", Reply.Deleted(DelAnswer.Refused, 3), c.deletes.delete(Kind.Album, ALBUM, g, 3))
        val asked = mutableListOf<Call.Delete>()
        for (a in DelAnswer.entries) {
            side.native.deletes = {
                asked += it
                Reply.Deleted(a, it.songs - 1)
            }
            assertEquals(Reply.Deleted(a, 2), c.deletes.delete(Kind.Album, ALBUM, g, 3))
        }
        val native = side.fake.library.generation.value
        assertEquals(List(DelAnswer.entries.size) { Call.Delete(Kind.Album, ALBUM, native, 3) }, asked)
    }

    @Test
    fun aDeathDuringADeleteThrowsDisconnected() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val c = connect(side).client
        val g = c.library.generation.value
        val inFlight = async(start = CoroutineStart.UNDISPATCHED) { runCatching { c.deletes.delete(Kind.Song, SONG, g, 1) }.exceptionOrNull() }
        side.die()
        val e = inFlight.await()
        assertTrue("$e", e is Disconnected)
    }

    private companion object {
        const val ALBUM = 5L
        const val OTHER = 6L
        const val NONE = 7L
        const val SONG = 11L
        const val ARTIST = 9L
        const val AHEAD = 5L
        const val LOADING = "library loading"
    }
}
