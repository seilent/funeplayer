package net.seilent.funeplayer.client

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.seilent.funekit.api.Disconnected
import net.seilent.funekit.api.Expired
import net.seilent.funekit.api.FailFast
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.PlayPrefs
import net.seilent.funekit.api.PlayThrough
import net.seilent.funekit.api.ResumeMode
import net.seilent.funekit.api.TrackSet
import net.seilent.funeplayer.engine.Native
import net.seilent.funeplayer.engine.NativeEvent
import net.seilent.funekit.fake.Fake
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.wire.Call
import net.seilent.funeplayer.wire.IFuneListener
import net.seilent.funeplayer.wire.Item
import net.seilent.funeplayer.wire.StateP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClientReconnectTest {
    private class Rescans(private val inner: Native) : Native by inner {
        val posted = AtomicInteger()

        override fun post(id: Long, call: Call) {
            if (call == Call.Rescan) posted.incrementAndGet()
            inner.post(id, call)
        }
    }

    private fun flows(c: FuneClient): List<Any?> = listOf(
        c.player.state.value,
        c.library.generation.value,
        c.library.roots.value,
        c.library.scan.value,
        c.quickplay.revision.value,
        c.favorites.revision.value,
        c.playlists.revision.value,
        c.settings.sound.value,
        c.eq.view.value,
        c.correction.view.value,
    )

    private fun flows(f: Fake, start: Long): List<Any?> = listOf(
        f.player.state.value,
        start shl BITS or f.library.generation.value,
        f.library.roots.value,
        f.library.scan.value,
        f.quickplay.revision.value,
        f.favorites.revision.value,
        f.playlists.revision.value,
        f.settings.sound.value,
        f.eq.view.value,
        f.correction.view.value,
    )

    @Test
    fun aDeathFailsCallsAndAReadWaitsThroughItAndAnswersAtTheNewStart() = runTest {
        val one = startPlayer(FakeSet.Main, 1)
        val rig = connect(one)
        val c = rig.client
        val view = c.library.view()
        val songs = view.page(Listing.Songs, 0, 2).rows.map { it.id }
        c.player.play(songs, 0, 0)
        c.quickplay.pin(Kind.Song, songs[1])
        c.favorites.toggle(songs[0])
        c.playlists.create(TrackSet.Ids(songs))
        c.settings.update(c.settings.sound.value.copy(gapless = false))
        c.eq.import(PRESET, PROFILE)
        c.correction.pick(PRESET)
        c.library.removeRoot(c.library.roots.value.last().uri)
        c.library.rescan()
        runCurrent()
        val before = flows(c)
        assertEquals(flows(one.fake, 1), before)

        val inFlight = async(start = CoroutineStart.UNDISPATCHED) { runCatching { c.player.next() }.exceptionOrNull() }
        one.die()
        assertTrue(inFlight.await() is Disconnected)
        assertTrue(runCatching { c.player.pause() }.exceptionOrNull() is Disconnected)
        val read = async { c.favorites.has(songs[0]) }
        runCurrent()
        assertFalse(read.isCompleted)
        assertEquals(before.drop(1), flows(c).drop(1))
        assertFalse(c.player.state.value.playing)

        val two = startPlayer(FakeSet.Main, 2)
        connect(rig, two)
        assertEquals(two.fake.favorites.has(songs[0]), read.await())
        val after = flows(c)
        assertEquals(flows(two.fake, 2), after)
        before.indices.forEach { assertNotEquals("flow $it", before[it], after[it]) }

        val old = runCatching { view.page(Listing.Albums, 0, 1) }.exceptionOrNull()
        assertTrue(old is Expired)
        assertEquals(view.generation, (old as Expired).generation)
        assertEquals(c.library.generation.value, c.library.view().page(Listing.Albums, 0, 1).generation)
        c.player.pause()
    }

    @Test
    fun aReadBeforeTheFirstReadyGenerationWaits() = runTest {
        val side = startCold(FakeSet.Main, 1)
        val rig = connect(side)
        val c = rig.client
        assertEquals(0L, c.library.generation.value)
        val n = rig.io.dispatches.get()
        val read = async { c.library.view().page(Listing.Albums, 0, 1) }
        runCurrent()
        assertFalse(read.isCompleted)
        assertEquals(n, rig.io.dispatches.get())
        checkNotNull(side.cold).load()
        runCurrent()
        val page = read.await()
        assertEquals(c.library.generation.value, page.generation)
        assertEquals(1L shl BITS or side.fake.library.generation.value, page.generation)
        assertTrue(page.total > 0)
    }

    @Test
    fun aReadAfterADeathWaitsForTheNewStartsReadyGeneration() = runTest {
        val one = startPlayer(FakeSet.Main, 1)
        val rig = connect(one)
        val c = rig.client
        val g = c.library.generation.value
        val song = c.library.view().page(Listing.Songs, 0, 1).rows.single().id
        one.die()
        val two = startCold(FakeSet.Main, 2)
        connect(rig, two)
        val n = rig.io.dispatches.get()
        val read = async { c.favorites.has(song) }
        runCurrent()
        assertFalse(read.isCompleted)
        assertEquals(n, rig.io.dispatches.get())
        assertEquals(g, c.library.generation.value)
        checkNotNull(two.cold).load()
        runCurrent()
        assertEquals(two.fake.favorites.has(song), read.await())
        assertEquals(2L shl BITS or two.fake.library.generation.value, c.library.generation.value)
    }

    @Test
    fun aCallBeforeTheReadyGenerationFailsFast() = runTest {
        val side = startCold(FakeSet.Main, 1)
        val rig = connect(side)
        val c = rig.client
        val song = trackOf(side.fake, "Slow Comet")
        val calls = side.remote.calls.get()
        assertTrue(runCatching { c.player.play(listOf(song), 0, 0) }.exceptionOrNull() is Disconnected)
        assertEquals(calls, side.remote.calls.get())
        checkNotNull(side.cold).load()
        runCurrent()
        c.player.play(listOf(song), 0, 0)
        runCurrent()
        assertEquals(song, side.fake.player.state.value.track)
    }

    @Test
    fun aReadUnderFailFastDuringADeathThrowsAtOnce() = runTest {
        val side = startCold(FakeSet.Main, 1)
        val rig = connect(side)
        val c = rig.client
        val unfixed = c.library.view()
        assertTrue(runCatching { withContext(FailFast) { unfixed.page(Listing.Albums, 0, 1) } }.exceptionOrNull() is Disconnected)
        checkNotNull(side.cold).load()
        runCurrent()
        val fixed = c.library.view()
        fixed.page(Listing.Albums, 0, 1)
        side.die()
        val n = rig.io.dispatches.get()
        assertTrue(runCatching { withContext(FailFast) { fixed.page(Listing.Albums, 0, 1) } }.exceptionOrNull() is Disconnected)
        assertTrue(runCatching { withContext(FailFast) { c.library.view().indexOf(Listing.Albums, Kind.Album, 1) } }.exceptionOrNull() is Disconnected)
        assertEquals(n, rig.io.dispatches.get())
    }

    @Test
    fun aGoneClientShowsThePlayerPausedAtThePositionReached() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val rig = connect(side)
        val c = rig.client
        c.player.play(listOf(trackOf(side.fake, "Slow Comet")), 0, 0)
        runCurrent()
        assertTrue(c.player.state.value.playing)
        advanceTimeBy(PLAYED_MS)
        runCurrent()
        val at = c.player.state.value.anchor.ms(clock()())
        side.die()
        val s = c.player.state.value
        assertFalse(s.playing)
        assertFalse(s.anchor.running)
        assertEquals(at, s.anchor.ms(clock()()))
        advanceTimeBy(PLAYED_MS)
        assertEquals(at, c.player.state.value.anchor.ms(clock()()))
    }

    @Test
    fun aCallbackOfADeadConnectionIsDropped() = runTest {
        val one = startPlayer(FakeSet.Main, 1)
        val rig = connect(one)
        val c = rig.client
        c.player.play(listOf(trackOf(one.fake, "Slow Comet")), 0, 0)
        runCurrent()
        one.die()
        val paused = c.player.state.value
        IFuneListener.Stub.asInterface(rig.listeners.single()).state(StateP(paused.copy(playing = true)))
        assertEquals(paused, c.player.state.value)
        val two = startPlayer(FakeSet.Main, 2)
        connect(rig, two)
        val seen = rig.listeners.last().calls.get()
        c.player.pause()
        assertEquals(2, rig.listeners.size)
        assertTrue(rig.listeners.last().calls.get() > seen)
    }

    @Test
    fun aDisconnectedOnALiveConnectionRetriesOnceThenWaitsForTheNext() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val rig = connect(side)
        val c = rig.client
        val view = c.library.view()
        rig.front.empties = 1
        assertEquals(view.generation, view.page(Listing.Albums, 0, 1).generation)
        rig.front.empties = 2
        val read = async { view.page(Listing.Albums, 0, 1) }
        runCurrent()
        assertFalse(read.isCompleted)
        assertEquals(0, rig.front.empties)
        connect(rig, side)
        assertEquals(view.generation, read.await().generation)
    }

    @Test
    fun aCallsExpiredRaisesTheFloor() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val rig = connect(side)
        val c = rig.client
        val g = c.library.generation.value
        assertTrue(runCatching { c.player.play(Listing.Albums, g + AHEAD, 0, 0) }.exceptionOrNull() is Expired)
        val view = c.library.view()
        assertEquals(g + AHEAD + 1, view.generation)
        val read = async { view.page(Listing.Albums, 0, 1) }
        runCurrent()
        assertFalse(read.isCompleted)
        read.cancel()
    }

    @Test
    fun aStartIdBelowTheLastCountsAsNewerAndResetsTheFloor() = runTest {
        val one = startPlayer(FakeSet.Main, HIGH_START)
        val rig = connect(one)
        val c = rig.client
        val g = c.library.generation.value
        assertTrue(runCatching { c.player.play(Listing.Albums, g + AHEAD, 0, 0) }.exceptionOrNull() is Expired)
        val waiting = c.library.view()
        one.die()
        val two = startPlayer(FakeSet.Main, 2)
        connect(rig, two)
        val now = c.library.generation.value
        assertEquals(2L shl BITS or two.fake.library.generation.value, now)
        assertEquals(now, c.library.view().generation)
        assertEquals(now, waiting.page(Listing.Albums, 0, 1).generation)
    }

    @Test
    fun anExpiredOfAnotherStartLeavesTheFloor() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val rig = connect(side)
        val c = rig.client
        val g = c.library.generation.value
        val other = OTHER_START shl BITS or 3
        assertTrue(runCatching { c.player.play(Listing.Albums, other, 0, 0) }.exceptionOrNull() is Expired)
        assertEquals(g, c.library.view().generation)
        assertEquals(g, c.library.view().page(Listing.Albums, 0, 1).generation)
    }

    @Test
    fun aViewByGenerationReadsThatSnapshot() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val rig = connect(side)
        val c = rig.client
        val g = c.library.generation.value
        side.fake.library.rescan()
        runCurrent()
        assertTrue(c.library.generation.value > g)
        assertEquals(g, c.library.view(g).page(Listing.Albums, 0, 1).generation)
    }

    @Test
    fun theStartRescanGoesOutToAWarmPlayerOnly() = runTest {
        var tap: Rescans? = null
        fun counted(start: Long, latencyMs: Long = 0, cold: Boolean = false): Side =
            startPlayer(FakeSet.Main, start, latencyMs) { n -> Rescans(if (cold) ColdNative(n) else n).also { tap = it } }

        val warm = counted(1)
        val warmTap = checkNotNull(tap)
        connect(client(rescan = true), warm)
        assertEquals(1, warmTap.posted.get())

        val cold = counted(2, cold = true)
        val coldTap = checkNotNull(tap)
        val rig = client(rescan = true)
        connect(rig, cold)
        assertEquals(0, coldTap.posted.get())
        cold.die()
        val next = counted(3)
        val nextTap = checkNotNull(tap)
        connect(rig, next)
        assertEquals(0, nextTap.posted.get())

        val busy = counted(4, SCAN_LATENCY)
        val busyTap = checkNotNull(tap)
        backgroundScope.launch { busy.fake.library.rescan() }
        runCurrent()
        assertTrue(busy.fake.library.scan.value.running)
        connect(client(rescan = true), busy)
        assertEquals(0, busyTap.posted.get())
    }

    private fun lines(prefix: String): List<String> = ShadowLog.getLogsForTag(TAG).map { it.msg }.filter { it.startsWith(prefix) }

    @Test
    fun aStartRescanThatAnswersDeadWhileTheServiceLivesGoesAtTheNextAttach() = runTest {
        var tap: Rescans? = null
        val side = startPlayer(FakeSet.Main, 1) { n -> Rescans(n).also { tap = it } }
        val rescans = checkNotNull(tap)
        val rig = client(rescan = true)
        val c = rig.client
        rig.provider.engine = side.engine
        c.connection.onServiceConnected(service, side.remote)
        side.remote.frozenDead = true
        runCurrent()
        assertEquals(listOf("start rescan: android.os.DeadObjectException"), lines("start rescan:"))
        assertTrue(side.remote.isBinderAlive)
        assertEquals(0, rescans.posted.get())

        side.remote.frozenDead = false
        val listener = rig.listeners.single()
        listener.frozen = true
        repeat(XRUNS) {
            side.native.xrun()
            runCurrent()
        }
        listener.frozen = false
        withTimeout(WAIT_MS) { c.player.state.first { it.xruns == XRUNS.toLong() } }
        runCurrent()
        assertEquals(1, rescans.posted.get())
        assertEquals(1, lines("start rescan:").size)
    }

    @Test
    fun aResyncThatAnswersDeadWhileTheServiceLivesAttachesAtTheNextGap() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val rig = connect(side)
        val c = rig.client
        val listener = rig.listeners.single()
        listener.frozen = true
        repeat(XRUNS) {
            side.native.xrun()
            runCurrent()
        }
        side.remote.frozenDead = true
        val dead = side.remote.calls.get()
        listener.frozen = false
        withTimeout(WAIT_MS) { c.player.state.first { it.xruns == XRUNS.toLong() } }
        runCurrent()
        assertEquals(dead + 1, side.remote.calls.get())
        assertEquals(listOf("attach: android.os.DeadObjectException"), lines("attach:"))
        assertTrue(side.remote.isBinderAlive)

        side.remote.frozenDead = false
        val calls = side.remote.calls.get()
        listener.frozen = true
        repeat(XRUNS) {
            side.native.xrun()
            runCurrent()
        }
        listener.frozen = false
        withTimeout(WAIT_MS) { c.player.state.first { it.xruns == 2L * XRUNS } }
        runCurrent()
        assertEquals(calls + 1, side.remote.calls.get())
        side.native.xrun()
        runCurrent()
        assertEquals(2L * XRUNS + 1, c.player.state.value.xruns)
        assertEquals(calls + 1, side.remote.calls.get())
        assertEquals(1, lines("attach:").size)
    }

    @Test
    fun aViewAfterExpiredWaitsForANewerGenerationAndAFrozenListenerGetsItsConflatedItemsOnTheRetry() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val rig = connect(side)
        val c = rig.client
        val old = c.library.view()
        val g = old.generation
        val (a, b) = old.page(Listing.Songs, 0, 2).rows.map { it.id }
        val revisions = mutableListOf<Long>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { c.favorites.revision.toList(revisions) }
        val listener = rig.listeners.single()

        listener.frozen = true
        side.fake.favorites.toggle(a)
        runCurrent()
        side.fake.favorites.toggle(b)
        runCurrent()
        side.fake.library.rescan()
        runCurrent()
        assertTrue(side.fake.library.generation.value > 1)
        advanceTimeBy(LEASE)
        assertEquals(g, c.library.generation.value)
        assertEquals(listOf(0L), revisions)

        val n = rig.io.dispatches.get()
        assertTrue(runCatching { old.page(Listing.Albums, 0, 1) }.exceptionOrNull() is Expired)
        assertEquals(n + 1, rig.io.dispatches.get())
        val retry = async { c.library.view().page(Listing.Albums, 0, 1) }
        runCurrent()
        assertFalse(retry.isCompleted)
        assertEquals(n + 1, rig.io.dispatches.get())

        listener.frozen = false
        val page = retry.await()
        assertTrue(page.generation > g)
        assertEquals(c.library.generation.value, page.generation)
        assertEquals(n + 2, rig.io.dispatches.get())
        assertEquals(listOf(0L, 2L), revisions)
    }

    @Test
    fun aGapInEventSequenceNumbersAttachesAgain() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val rig = connect(side)
        val c = rig.client
        val listener = rig.listeners.single()
        val calls = side.remote.calls.get()
        listener.frozen = true
        repeat(XRUNS) {
            side.native.xrun()
            runCurrent()
        }
        assertEquals(calls, side.remote.calls.get())
        listener.frozen = false
        withTimeout(WAIT_MS) { c.player.state.first { it.xruns == XRUNS.toLong() } }
        runCurrent()
        assertEquals(calls + 1, side.remote.calls.get())
        side.native.xrun()
        runCurrent()
        assertEquals(XRUNS + 1L, c.player.state.value.xruns)
        assertEquals(calls + 1, side.remote.calls.get())
    }

    @Test
    fun aModesSetBeforeThePlayStateArrivesAnswersDisconnected() = runTest {
        var hide = true
        val side = startPlayer(FakeSet.Main, 1) { n ->
            object : Native by n {
                override fun items(): List<Item> = n.items().filter { !hide || it !is Item.PlayState }

                override fun listen(sink: (NativeEvent) -> Unit) = n.listen { e ->
                    if (!hide || e !is NativeEvent.Change || e.item !is Item.PlayState) sink(e)
                }
            }
        }
        val c = connect(side).client
        val stored = PlayPrefs(PlayThrough.Albums, null, ResumeMode.Track)
        side.fake.modes.set(stored)
        runCurrent()
        assertTrue(runCatching { withContext(FailFast) { c.modes.set(PlayPrefs(resume = ResumeMode.Off)) } }.exceptionOrNull() is Disconnected)
        assertEquals("a set before the play state reaches nothing", stored, side.fake.modes.prefs.value)
        hide = false
        side.fake.modes.set(stored.copy(resume = ResumeMode.Position))
        runCurrent()
        assertEquals(ResumeMode.Position, c.modes.prefs.value.resume)
        c.modes.set(stored)
        runCurrent()
        assertEquals("a set once the play state is seen reaches the player", stored, side.fake.modes.prefs.value)
    }

    @Test
    fun aGapTheNativeReportsAttachesAgain() = runTest {
        var skip = 0
        val side = startPlayer(FakeSet.Main, 1) { n ->
            object : Native by n {
                override fun listen(sink: (NativeEvent) -> Unit) = n.listen { e ->
                    if (e is NativeEvent.Event && skip > 0) {
                        sink(NativeEvent.Event(e.event, skip))
                        skip = 0
                    } else {
                        sink(e)
                    }
                }
            }
        }
        val rig = connect(side)
        val c = rig.client
        val calls = side.remote.calls.get()
        side.native.xrun()
        runCurrent()
        assertEquals(calls, side.remote.calls.get())
        skip = 3
        side.native.xrun()
        runCurrent()
        withTimeout(WAIT_MS) { c.player.state.first { it.xruns == 2L } }
        runCurrent()
        assertEquals(calls + 1, side.remote.calls.get())
    }

    @Test
    fun aListenerWhoseBinderDiesIsDropped() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val rig = connect(side)
        val listener = rig.listeners.single()
        listener.die()
        runCurrent()
        val seen = listener.calls.get()
        side.native.xrun()
        runCurrent()
        assertEquals(seen, listener.calls.get())
    }

    @Test
    fun aListenerThatAnswersDeadIsDroppedAfterOneTry() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val rig = connect(side)
        val listener = rig.listeners.single()
        listener.dead = true
        side.native.xrun()
        runCurrent()
        val seen = listener.calls.get()
        assertTrue(seen > 0)
        side.native.xrun()
        runCurrent()
        advanceTimeBy(LEASE)
        assertEquals(seen, listener.calls.get())
    }

    @Test
    fun aListenerThatAnswersDeadWhileItsBinderLivesIsKeptAndGetsItsConflatedItemsOnTheRetry() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val rig = connect(side)
        val c = rig.client
        val (a, b) = c.library.view().page(Listing.Songs, 0, 2).rows.map { it.id }
        val revisions = mutableListOf<Long>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { c.favorites.revision.toList(revisions) }
        val listener = rig.listeners.single()

        listener.frozenDead = true
        side.fake.favorites.toggle(a)
        runCurrent()
        side.fake.favorites.toggle(b)
        runCurrent()
        advanceTimeBy(RETRY_MS)
        runCurrent()
        assertTrue(listener.isBinderAlive)
        assertEquals(listOf(0L), revisions)

        listener.frozenDead = false
        advanceTimeBy(RETRY_MS)
        runCurrent()
        assertEquals(listOf(0L, 2L), revisions)
        side.native.xrun()
        runCurrent()
        assertEquals(1L, c.player.state.value.xruns)
    }

    @Test
    fun aReplyDeliveredOnTheRetryFindsTheStateItsCallCaused() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val rig = connect(side)
        val c = rig.client
        val song = c.library.view().page(Listing.Songs, 0, 1).rows.single().id
        val listener = rig.listeners.single()

        listener.frozen = true
        val seen = async(UnconfinedTestDispatcher(testScheduler)) {
            c.player.play(listOf(song), 0, 0)
            c.player.state.value
        }
        runCurrent()
        side.native.xrun()
        runCurrent()
        assertFalse(seen.isCompleted)

        listener.frozen = false
        advanceTimeBy(RETRY_MS)
        runCurrent()
        val st = seen.await()
        assertEquals(song, st.track)
        assertTrue(st.playing)
    }

    @Test
    fun aViewWaitingForANewerGenerationWaitsThroughADeath() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val rig = connect(side)
        val c = rig.client
        val old = c.library.view()
        rig.listeners.single().frozen = true
        side.fake.library.rescan()
        runCurrent()
        advanceTimeBy(LEASE)
        assertTrue(runCatching { old.page(Listing.Albums, 0, 1) }.exceptionOrNull() is Expired)
        val retry = async { c.library.view().page(Listing.Albums, 0, 1) }
        runCurrent()
        assertFalse(retry.isCompleted)

        side.die()
        runCurrent()
        assertFalse(retry.isCompleted)
        val two = startPlayer(FakeSet.Main, 2)
        connect(rig, two)
        assertEquals(2L shl BITS or two.fake.library.generation.value, retry.await().generation)
    }

    private companion object {
        const val RETRY_MS = 1_000L
        const val PLAYED_MS = 2_000L
        const val AHEAD = 5L
        const val HIGH_START = 5L
        const val OTHER_START = 7L
        const val SCAN_LATENCY = 40L
        const val BITS = 32
        const val XRUNS = 300
        const val WAIT_MS = 60_000L
        const val PRESET = "Room One"
        const val PROFILE = "Preamp: -6.2 dB\nFilter 1: ON PK Fc 105 Hz Gain -2.4 dB Q 0.70"
        const val TAG = "fp-player"
    }
}
