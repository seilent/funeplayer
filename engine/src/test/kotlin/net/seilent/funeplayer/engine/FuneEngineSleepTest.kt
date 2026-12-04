package net.seilent.funeplayer.engine

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.api.PlayerState
import net.seilent.funeplayer.wire.Answer
import net.seilent.funeplayer.wire.Call
import net.seilent.funeplayer.wire.EventP
import net.seilent.funeplayer.wire.Fault
import net.seilent.funeplayer.wire.IFune
import net.seilent.funeplayer.wire.IFuneListener
import net.seilent.funeplayer.wire.Item
import net.seilent.funeplayer.wire.ItemP
import net.seilent.funeplayer.wire.Query
import net.seilent.funeplayer.wire.Reply
import net.seilent.funeplayer.wire.ReplyP
import net.seilent.funeplayer.wire.StateP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FuneEngineSleepTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private class Core(playing: Boolean = true) : Native {
        val posted = CopyOnWriteArrayList<Call>()

        @Volatile
        var now = PlayerState(queueSize = 2, index = 0, track = A, playing = playing)

        @Volatile
        private var sink: (NativeEvent) -> Unit = {}

        override fun listen(sink: (NativeEvent) -> Unit) {
            this.sink = sink
        }

        override fun post(id: Long, call: Call) {
            posted += call
            now = when (call) {
                Call.Pause, Call.Stop -> now.copy(playing = false)
                Call.Resume -> now.copy(playing = true)
                is Call.Play -> PlayerState(queueSize = call.ids.size, queueRevision = now.queueRevision + 1, index = call.index, track = call.ids[call.index], playing = true)
                Call.Clear -> PlayerState(queueRevision = now.queueRevision + 1)
                else -> now
            }
            sink(NativeEvent.State(now))
            sink(NativeEvent.Done(id, Reply.Done))
        }

        fun emit(s: PlayerState) {
            now = s
            sink(NativeEvent.State(s))
        }

        override fun duck(on: Boolean) = Unit

        override fun state(): PlayerState = now

        override fun items(): List<Item> = emptyList()

        override fun query(generation: Long, query: Query): Answer = throw UnsupportedOperationException()

        override fun art(generation: Long, ref: ArtRef, maxSide: Int): ArtFile? = null
    }

    private class Seen : IFuneListener.Stub() {
        val states = CopyOnWriteArrayList<PlayerState>()

        override fun attached(seq: Long) {}

        override fun reply(id: Long, reply: ReplyP?) {}

        override fun state(state: StateP?) {
            state?.let { states += it.value }
        }

        override fun event(seq: Long, event: EventP?) {}

        override fun flow(item: ItemP?) {}
    }

    private class Run(val engine: FuneEngine, val core: Core, val life: Job) {
        var pauses = 0
    }

    private var offset = 0L
    private val waits = mutableListOf<Long>()
    private val lines = CopyOnWriteArrayList<String>()

    private fun TestScope.start(core: Core = Core(), boot: String? = BOOT, store: SyncedFile? = null): Run {
        val life = Job(backgroundScope.coroutineContext[Job])
        val scope = CoroutineScope(backgroundScope.coroutineContext + life)
        val wait: suspend (Long) -> Unit = { ms ->
            waits += ms
            delay(ms)
        }
        val engine = FuneEngine(
            core, scope, { testScheduler.currentTime * MILLI + offset }, StandardTestDispatcher(testScheduler), StandardTestDispatcher(testScheduler),
            LEASE, 1, boot, store, wait, { lines += it },
        )
        val r = Run(engine, core, life)
        scope.launch(UnconfinedTestDispatcher(testScheduler)) { engine.pauses.collect { r.pauses++ } }
        runCurrent()
        return r
    }

    private fun store(dir: File) = SyncedFile(dir, SLEEP)

    private fun stored(dir: File): String = File(dir, SLEEP).readText()

    private suspend fun Run.sleep(minutes: Int) = assertEquals(Reply.Done, engine.call(Call.Sleep(minutes)))

    private val Run.at: Long? get() = engine.state.value.sleepAtNanos

    private fun pausedAfterPlaying(seen: Seen): PlayerState? {
        val states = seen.states.toList()
        val i = states.indexOfFirst { it.playing }
        return if (i < 0) null else states.drop(i).firstOrNull { !it.playing }
    }

    @Test
    fun theDeadlineRidesEveryStateAndTheAttachSnapshot() = runTest {
        val r = start()
        r.sleep(30)
        assertEquals(30 * MINUTE, r.at)
        r.core.emit(r.core.now.copy(xruns = 1))
        runCurrent()
        assertEquals(1L, r.engine.state.value.xruns)
        assertEquals("a native state carries the deadline", 30 * MINUTE, r.at)
        val seen = Seen()
        IFune.Stub.asInterface(r.engine.binder).attach(seen)
        runCurrent()
        assertEquals("the attach snapshot carries the deadline", 30 * MINUTE, seen.states.first().sleepAtNanos)
        assertFalse(r.engine.state.value.sleepEnd)
    }

    @Test
    fun zeroMinutesCancels() = runTest {
        val r = start()
        r.sleep(30)
        r.sleep(0)
        assertNull(r.at)
        advanceTimeBy(31 * MINUTE_MS)
        assertEquals(emptyList<Call>(), r.core.posted)
        assertEquals(0, r.pauses)
    }

    @Test
    fun minutesOutsideZeroTo999AnswerArgument() = runTest {
        val r = start()
        for (bad in listOf(-1, 1000)) {
            val reply = r.engine.call(Call.Sleep(bad))
            assertTrue("$bad: $reply", reply is Reply.Failed && reply.fault == Fault.Argument)
            assertNull("$bad", r.at)
        }
        r.sleep(999)
        assertEquals(999 * MINUTE, r.at)
    }

    @Test
    fun theFiringPostsOnePauseAndEmitsPausesPlayingOrNot() = runTest {
        val r = start()
        r.sleep(1)
        advanceTimeBy(MINUTE_MS + 1)
        assertEquals("playing: one pause", listOf(Call.Pause), r.core.posted)
        assertEquals("playing: pauses emitted", 1, r.pauses)
        assertNull(r.at)
        assertFalse(r.engine.state.value.playing)
        r.sleep(1)
        advanceTimeBy(MINUTE_MS + 1)
        assertEquals("paused: one pause more", listOf(Call.Pause, Call.Pause), r.core.posted)
        assertEquals("paused: pauses emitted", 2, r.pauses)
        assertNull(r.at)
    }

    @Test
    fun aReplacedTimersFirstDeadlineFiresAndWakesNothing() = runTest {
        val r = start()
        r.sleep(30)
        r.sleep(60)
        advanceTimeBy(30 * MINUTE_MS + 1)
        assertEquals(emptyList<Call>(), r.core.posted)
        assertEquals("the replaced timer's job is gone", listOf(30 * MINUTE_MS, 60 * MINUTE_MS), waits)
        advanceTimeBy(30 * MINUTE_MS)
        assertEquals(listOf(Call.Pause), r.core.posted)
    }

    @Test
    fun aResumeAfterAPassedDeadlineFiresFirstThenPlays() = runTest {
        val r = start()
        r.sleep(30)
        assertEquals(Reply.Done, r.engine.call(Call.Pause))
        offset += 31 * MINUTE
        assertEquals(Reply.Done, r.engine.call(Call.Resume))
        assertEquals(listOf(Call.Pause, Call.Pause, Call.Resume), r.core.posted)
        assertEquals("the firing emits pauses, the own pause none", 1, r.pauses)
        assertTrue("the resume plays", r.engine.state.value.playing)
        assertNull(r.at)
    }

    @Test
    fun aNativeStateTurningPlayingPastTheDeadlineIsPaused() = runTest {
        val r = start()
        assertEquals(Reply.Done, r.engine.call(Call.Pause))
        r.sleep(30)
        offset += 31 * MINUTE
        r.core.emit(r.core.now.copy(playing = true))
        runCurrent()
        assertEquals(listOf(Call.Pause, Call.Pause), r.core.posted)
        assertFalse(r.engine.state.value.playing)
        assertNull(r.at)
    }

    @Test
    fun aNewQueueAStopAndAClearKeepTheDeadline() = runTest {
        val r = start()
        r.sleep(30)
        for (c in listOf(Call.Play(listOf(B, A), 0, 0), Call.Stop, Call.Clear)) {
            assertEquals("$c", Reply.Done, r.engine.call(c))
            assertEquals("$c", 30 * MINUTE, r.at)
        }
    }

    @Test
    fun aRestartInTheSameBootArmsTheStoredTimer() = runTest {
        val dir = tmp.newFolder()
        val first = start(store = store(dir))
        first.sleep(30)
        assertEquals("$BOOT ${30 * MINUTE}", stored(dir))
        first.life.cancel()
        advanceTimeBy(5 * MINUTE_MS)
        val second = start(store = store(dir))
        assertEquals(30 * MINUTE, second.at)
        advanceTimeBy(25 * MINUTE_MS + 1)
        assertEquals(listOf(Call.Pause), second.core.posted)
        assertEquals("$BOOT 0", stored(dir))
    }

    @Test
    fun aNewBootIdClearsTheStoredTimer() = runTest {
        val dir = tmp.newFolder()
        val first = start(store = store(dir))
        first.sleep(30)
        first.life.cancel()
        val second = start(boot = OTHER, store = store(dir))
        assertNull(second.at)
        assertTrue(lines.toString(), "sleep timer dropped, new boot" in lines)
        assertEquals("$OTHER 0", stored(dir))
        advanceTimeBy(31 * MINUTE_MS)
        assertEquals(emptyList<Call>(), second.core.posted)
    }

    @Test
    fun anUnknownIdOnEitherSideClearsTheStoredTimerAndLogs() = runTest {
        for ((before, now) in listOf(null to BOOT, BOOT to null)) {
            val dir = tmp.newFolder()
            lines.clear()
            val first = start(boot = before, store = store(dir))
            first.sleep(30)
            first.life.cancel()
            val second = start(boot = now, store = store(dir))
            assertNull("$before then $now", second.at)
            assertTrue("$before then $now: $lines", "sleep timer dropped, no boot id" in lines)
            second.life.cancel()
        }
    }

    @Test
    fun aPassedDeadlineInTheStoreClearsWithNoPause() = runTest {
        val dir = tmp.newFolder()
        val first = start(store = store(dir))
        first.sleep(1)
        first.life.cancel()
        advanceTimeBy(2 * MINUTE_MS)
        val second = start(store = store(dir))
        runCurrent()
        assertEquals(emptyList<Call>(), second.core.posted)
        assertNull(second.at)
        assertEquals("$BOOT 0", stored(dir))
    }

    @Test
    fun aMissingUnreadableOrUnparsedStoreReadsAsNoTimerAndTheEngineStarts() = runTest {
        val forms = listOf<Pair<String, (File) -> Unit>>(
            "missing" to {},
            "unreadable" to { File(it, SLEEP).mkdirs() },
            "unparsed" to { File(it, SLEEP).writeText("x") },
        )
        for ((name, make) in forms) {
            val dir = tmp.newFolder()
            make(dir)
            lines.clear()
            val r = start(store = store(dir))
            assertEquals(name, Reply.Done, withTimeout(WAIT_MS) { r.engine.call(Call.Pause) })
            assertNull(name, r.at)
            assertTrue("$name: $lines", lines.any { it.endsWith("no sleep timer") })
            r.life.cancel()
        }
    }

    @Test
    fun aFailedStoreWriteLogsAndTheTimerRuns() = runTest {
        val r = start(store = store(tmp.newFile()))
        r.sleep(30)
        assertEquals(30 * MINUTE, r.at)
        assertTrue(lines.toString(), "$SLEEP not written" in lines)
        advanceTimeBy(30 * MINUTE_MS + 1)
        assertEquals(listOf(Call.Pause), r.core.posted)
    }

    @Test
    fun aSleepAndAResumeAtOnceKeepTheDeadlineAndTheFiringClearsItBeforeThePausedState() = runBlocking {
        val cmd = Executors.newSingleThreadExecutor()
        val pub = Executors.newSingleThreadExecutor()
        val scope = CoroutineScope(SupervisorJob())
        val gate = CompletableDeferred<Unit>()
        val clock = AtomicLong()
        val core = Core(playing = false)
        try {
            val engine = FuneEngine(core, scope, clock::get, cmd.asCoroutineDispatcher(), pub.asCoroutineDispatcher(), LEASE, 1, wait = { gate.await() })
            val seen = Seen()
            IFune.Stub.asInterface(engine.binder).attach(seen)
            val sleep = async { engine.call(Call.Sleep(30)) }
            val resume = async { engine.call(Call.Resume) }
            assertEquals(Reply.Done, withTimeout(WAIT_MS) { sleep.await() })
            assertEquals(Reply.Done, withTimeout(WAIT_MS) { resume.await() })
            val playing = withTimeout(WAIT_MS) { engine.state.first { it.playing } }
            assertEquals("the resume keeps the new deadline", 30 * MINUTE, playing.sleepAtNanos)
            clock.set(31 * MINUTE)
            gate.complete(Unit)
            withTimeout(WAIT_MS) { engine.state.first { !it.playing } }
            withTimeout(WAIT_MS) { while (pausedAfterPlaying(seen) == null) delay(POLL_MS) }
            val paused = checkNotNull(pausedAfterPlaying(seen))
            assertNull("the firing clears the deadline before the paused state", paused.sleepAtNanos)
            assertEquals(listOf(Call.Resume, Call.Pause), core.posted)
        } finally {
            scope.cancel()
            cmd.shutdownNow()
            pub.shutdownNow()
        }
    }

    private companion object {
        const val A = 11L
        const val B = 12L
        const val LEASE = 60_000L
        const val MILLI = 1_000_000L
        const val MINUTE = 60_000_000_000L
        const val MINUTE_MS = 60_000L
        const val WAIT_MS = 5_000L
        const val POLL_MS = 10L
        const val BOOT = "6f2c1d3a-9b8e-4c7d-a1f0-2e3d4c5b6a79"
        const val OTHER = "0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"
        const val SLEEP = "player-sleep"
    }
}
