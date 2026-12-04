package net.seilent.funeplayer.launcher.ui

import kotlinx.coroutines.runBlocking
import net.seilent.funekit.api.Disconnected
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funekit.screens.music.overlay.DeleteDone
import net.seilent.funekit.screens.music.overlay.SheetKind
import net.seilent.funekit.screens.music.overlay.SheetTarget
import net.seilent.funeplayer.client.Deletes
import net.seilent.funeplayer.wire.Call
import net.seilent.funeplayer.wire.DelAnswer
import net.seilent.funeplayer.wire.DeleteOffer
import net.seilent.funeplayer.wire.Reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SheetDeletesTest {
    private class Asked(val offer: DeleteOffer? = null) : Deletes {
        var answer: () -> Reply.Deleted = { Reply.Deleted(DelAnswer.Done, 0) }
        var guarded = false
        val offers = mutableListOf<Pair<Long, Long>>()
        val asks = mutableListOf<Triple<Kind, Long, Long>>()
        val deletes = mutableListOf<Call.Delete>()

        override suspend fun offer(album: Long, generation: Long): DeleteOffer? {
            offers += album to generation
            return offer
        }

        override suspend fun deleting(kind: Kind, id: Long, generation: Long): Boolean {
            asks += Triple(kind, id, generation)
            return guarded
        }

        override suspend fun delete(kind: Kind, id: Long, generation: Long, songs: Int): Reply.Deleted {
            deletes += Call.Delete(kind, id, generation, songs)
            return answer()
        }
    }

    private val song = SheetTarget(SheetKind.Song, "a song", Listing.Songs, GEN, 0, SONG, Kind.Song, SONG)
    private val album = SheetTarget(SheetKind.Album, "an album", Listing.AlbumTracks(ALBUM), GEN, pin = Kind.Album, id = ALBUM)

    @Test
    fun aSongNeedsNoRead() = runBlocking {
        val d = Asked()
        val del = requireNotNull(sheetDeleteOf(song, d))
        assertEquals(0, del.songs)
        assertNull(del.artist)
        assertTrue("a song reads no offer", d.offers.isEmpty())
        assertEquals(DeleteDone.Done, del.delete(0))
        assertEquals(listOf(Call.Delete(Kind.Song, SONG, GEN, 1)), d.deletes)
    }

    @Test
    fun anAlbumWithoutAnOfferGivesNull() = runBlocking {
        val d = Asked()
        assertNull(sheetDeleteOf(album, d))
        assertEquals(listOf(ALBUM to GEN), d.offers)
        assertTrue(d.deletes.isEmpty())
    }

    @Test
    fun theCallCarriesKindIdGenerationAndTheOffersCount() = runBlocking {
        val d = Asked(DeleteOffer(4, ARTIST))
        val del = requireNotNull(sheetDeleteOf(album, d))
        assertEquals(4, del.songs)
        assertEquals(ARTIST, del.artist)
        assertEquals(DeleteDone.Done, del.delete(0))
        assertEquals(listOf(Call.Delete(Kind.Album, ALBUM, GEN, 4)), d.deletes)
    }

    @Test
    fun eachAnswerMapsToItsOutcome() = runBlocking {
        val want = mapOf(
            DelAnswer.Done to DeleteDone.Done,
            DelAnswer.Partly to DeleteDone.Partly(2),
            DelAnswer.Refused to DeleteDone.Refused,
            DelAnswer.ReadOnly to DeleteDone.ReadOnly,
            DelAnswer.Cue to DeleteDone.Cue,
            DelAnswer.NoCard to DeleteDone.NoCard,
            DelAnswer.NoWrite to DeleteDone.Words(NO_WRITE, NO_WRITE_HINT),
            DelAnswer.Running to DeleteDone.Done,
        )
        assertEquals(DelAnswer.entries.toSet(), want.keys)
        val d = Asked(DeleteOffer(3, null))
        val del = requireNotNull(sheetDeleteOf(album, d))
        for ((a, done) in want) {
            d.answer = { Reply.Deleted(a, 2) }
            assertEquals("$a", done, del.delete(0))
        }
    }

    @Test
    fun aDisconnectedMapsToRefused() = runBlocking {
        val d = Asked()
        d.answer = { throw Disconnected() }
        assertEquals(DeleteDone.Refused, requireNotNull(sheetDeleteOf(song, d)).delete(0))
    }

    @Test
    fun otherKindsOfferNoDelete() = runBlocking {
        val d = Asked(DeleteOffer(3, null))
        for (k in SheetKind.entries - SheetKind.Song - SheetKind.Album) {
            assertNull("$k", sheetDeleteOf(SheetTarget(k, "x", null, GEN, id = ALBUM), d))
        }
        assertTrue(d.offers.isEmpty())
    }

    @Test
    fun aSongAsksWhetherItsTrackIsBeingDeleted() = runBlocking {
        val d = Asked()
        assertFalse(sheetDeletingOf(song, d))
        d.guarded = true
        assertTrue(sheetDeletingOf(song, d))
        assertEquals(List(2) { Triple(Kind.Song, SONG, GEN) }, d.asks)
    }

    @Test
    fun anAlbumAsksWhetherItIsBeingDeleted() = runBlocking {
        val d = Asked()
        assertFalse(sheetDeletingOf(album, d))
        d.guarded = true
        assertTrue(sheetDeletingOf(album, d))
        assertEquals(List(2) { Triple(Kind.Album, ALBUM, GEN) }, d.asks)
    }

    @Test
    fun otherKindsAreNeverBeingDeleted() = runBlocking {
        val d = Asked()
        d.guarded = true
        for (k in SheetKind.entries - SheetKind.Song - SheetKind.Album) {
            assertFalse("$k", sheetDeletingOf(SheetTarget(k, "x", null, GEN, id = ALBUM), d))
        }
        assertTrue(d.asks.isEmpty())
    }

    private companion object {
        const val GEN = 7L
        const val SONG = 11L
        const val ALBUM = 12L
        const val ARTIST = 13L
    }
}
