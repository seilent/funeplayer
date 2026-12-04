package net.seilent.funeplayer.client

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.seilent.funekit.api.Busy
import net.seilent.funekit.api.Card
import net.seilent.funekit.api.EqResult
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.NoCard
import net.seilent.funekit.api.NoSpace
import net.seilent.funekit.api.Refused
import net.seilent.funekit.api.Renamed
import net.seilent.funekit.api.TrackSet
import net.seilent.funekit.api.engine.EqAnswer
import net.seilent.funekit.fake.Fake
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.engine.FakeNative
import net.seilent.funeplayer.engine.Native
import net.seilent.funeplayer.engine.NativeEvent
import net.seilent.funeplayer.wire.Call
import net.seilent.funeplayer.wire.Fault
import net.seilent.funeplayer.wire.Reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClientOutcomeTest {
    private class Answers(private val inner: Native) : Native by inner {
        var next: Reply? = null
        private var sink: (NativeEvent) -> Unit = {}

        override fun listen(sink: (NativeEvent) -> Unit) {
            this.sink = sink
            inner.listen(sink)
        }

        override fun post(id: Long, call: Call) {
            val r = next ?: return inner.post(id, call)
            next = null
            sink(NativeEvent.Done(id, r))
        }
    }

    @Test
    fun eachFaultThrowsItsExceptionWithItsText() = runTest {
        var answers: Answers? = null
        val side = startPlayer(FakeSet.Main, 1) { n -> Answers(n).also { answers = it } }
        val c = connect(side).client
        val a = checkNotNull(answers)
        val faults = listOf<Pair<Reply, (Throwable?) -> Boolean>>(
            Reply.Failed(Fault.Argument, "kind") to { e: Throwable? -> e is IllegalArgumentException && e.message == "kind" },
            Reply.Failed(Fault.State, "state") to { e: Throwable? -> e is IllegalStateException && e.message == "state" },
            Reply.Failed(Fault.Busy, "list busy") to { e: Throwable? -> e is Busy && e.text == "list busy" },
            Reply.Failed(Fault.Refused, "") to { e: Throwable? -> e is Refused && e.text.isEmpty() },
            Reply.Failed(Fault.Refused, "card read only") to { e: Throwable? -> e is Refused && e.text == "card read only" },
            Reply.Failed(Fault.NoCard, "card not available") to { e: Throwable? -> e is NoCard },
            Reply.Failed(Fault.NoSpace, "no space") to { e: Throwable? -> e is NoSpace },
            Reply.Failed(Fault.Internal, "threw") to { e: Throwable? ->
                e is RuntimeException && e !is IllegalStateException && e !is IllegalArgumentException && e.message == "threw"
            },
        )
        for ((reply, typed) in faults) {
            a.next = reply
            val e = runCatching { c.quickplay.pin(Kind.Song, 1) }.exceptionOrNull()
            assertTrue("$reply: $e", typed(e))
        }
        c.quickplay.pin(Kind.Song, 1)
    }

    @Test
    fun aRenameAnswersItsOutcomeAndItsFaultsThrow() = runTest {
        var answers: Answers? = null
        val side = startPlayer(FakeSet.Main, 1) { n -> Answers(n).also { answers = it } }
        val c = connect(side).client
        val a = checkNotNull(answers)
        for (r in Renamed.entries) {
            a.next = Reply.Renamed(r)
            assertEquals(r, c.playlists.rename(LIST, MIX))
        }
        a.next = Reply.Failed(Fault.Refused, "")
        val refused = runCatching { c.playlists.rename(LIST, MIX) }.exceptionOrNull()
        assertTrue("$refused", refused is Refused)
        a.next = Reply.Failed(Fault.NoCard, "card not available")
        val card = runCatching { c.playlists.rename(LIST, MIX) }.exceptionOrNull()
        assertTrue("$card", card is NoCard)
        for (e in EqAnswer.entries) {
            a.next = Reply.Eq(e, MIX, emptyList())
            assertEquals(EqResult(e, MIX), c.eq.rename("Room One", MIX))
        }
    }

    @Test
    fun aThrowOutsideTheSeamOnTheFakeAnswersAnInternalFault() = runTest {
        val fake = Fake(backgroundScope, clock(), FakeSet.Main, 0, LEASE, offersQuickplay = false)
        val native = FakeNative(fake, backgroundScope, app.cacheDir)
        val done = mutableListOf<NativeEvent.Done>()
        native.listen { if (it is NativeEvent.Done) done += it }
        native.post(PIN, Call.Pin(Kind.Song, 1))
        runCurrent()
        assertEquals(listOf(NativeEvent.Done(PIN, Reply.Failed(Fault.Internal, "no quickplay"))), done)
    }

    @Test
    fun theFakeOutcomesCrossAsTheirExceptions() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val c = connect(side).client
        val view = c.library.view()
        val song = view.page(Listing.Songs, 0, 1).rows.single().id
        val list = view.page(Listing.Playlists, 0, 100).rows.first { !it.writable }
        val refused = runCatching { c.playlists.add(list.id, TrackSet.Ids(listOf(song))) }.exceptionOrNull()
        assertTrue("$refused", refused is Refused)
        side.fake.card(Card.Out)
        val gone = runCatching { c.player.play(listOf(song), 0, 0) }.exceptionOrNull()
        assertTrue("$gone", gone is NoCard)
        side.fake.card(Card.Present)
        c.player.play(listOf(song), 0, 0)
    }

    @Test
    fun aBusyPageReadThrowsBusyWithItsTextAndTheNextReadAnswers() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val view = connect(side).client.library.view()
        val want = view.page(Listing.Songs, 0, 5)
        side.fake.busyNext("index busy")
        val e = runCatching { view.page(Listing.Songs, 0, 5) }.exceptionOrNull()
        assertTrue("$e", e is Busy && e.text == "index busy")
        assertEquals(want, view.page(Listing.Songs, 0, 5))
    }

    @Test
    fun aBusyArtReadThrowsBusyWithItsTextAndTheNextReadAnswers() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val view = connect(side).client.library.view()
        val albums = view.page(Listing.Albums, 0, 100).rows
        val ref = checkNotNull(albums.firstNotNullOfOrNull { it.art }) { "an album with art" }
        val want = view.art(ref, SIDE)
        assertNotNull(want)
        side.fake.busyNext("art busy")
        val e = runCatching { view.art(ref, SIDE) }.exceptionOrNull()
        assertTrue("$e", e is Busy && e.text == "art busy")
        assertTrue(want.contentEquals(view.art(ref, SIDE)))
    }

    private companion object {
        const val SIDE = 64
        const val PIN = 7L
        const val LIST = 9L
        const val MIX = "Road Mix"
    }
}
