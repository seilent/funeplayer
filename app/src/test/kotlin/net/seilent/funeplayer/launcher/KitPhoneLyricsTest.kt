package net.seilent.funeplayer.launcher

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.screens.music.nowplaying.PhoneRepeat
import net.seilent.funekit.screens.music.nowplaying.PhoneTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.PriorityQueue
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.Callable
import java.util.concurrent.Delayed
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KitPhoneLyricsTest {
    private val sched = ManualScheduler()
    private val shown = MutableStateFlow(true)
    private lateinit var kit: KitPhoneLyrics
    private val phone = PhoneLyrics({ sched.execute(it); true }, { PhoneLyrics.Found.Copy(BODY, "lrclib") }, { kit.poke() })

    @Before
    fun setUp() {
        kit = KitPhoneLyrics(phone, { track() }, shown, { false }, { sched.now }, sched)
    }

    private fun track(title: String = "Idol") = PhoneTrack("Pixel", title, "YOASOBI", "THE BOOK 3", true, false, 213_000, 0, 0, 1f, false, PhoneRepeat.Off, 3, 12, null)

    @Test
    fun theSettledCopyReadsUnshiftedWithItsOffsetAndAnOffsetChangeBumpsTheRevision() = runBlocking {
        kit.poke()
        sched.advance(PhoneLyrics.SETTLE_MS)
        val at = kit.revision.value
        assertTrue("premise: the settled copy bumps the revision", at > 0)
        assertEquals("the copy reads unshifted", LINES, kit.lyrics(track())?.lines())
        assertEquals(0, kit.offsetMs(track()))
        phone.offset(PhoneKey("Idol", "YOASOBI"), 500)
        kit.poke()
        sched.advance(0)
        assertEquals("an offset change bumps the revision once", at + 1, kit.revision.value)
        assertEquals("the copy stays unshifted, the kit shifts it", LINES, kit.lyrics(track())?.lines())
        assertEquals(500, kit.offsetMs(track()))
        assertNull("a track that is not the settled key reads nothing", kit.lyrics(track("Other")))
    }

    private class ManualScheduler : AbstractExecutorService(), ScheduledExecutorService {
        var now = 0L
            private set
        private var seq = 0L
        private val tasks = PriorityQueue<Task>()

        inner class Task(val at: Long, private val n: Long, val run: Runnable) : ScheduledFuture<Unit> {
            private var cancelled = false
            private var done = false

            fun fire() {
                if (cancelled) return
                done = true
                run.run()
            }

            override fun compareTo(other: Delayed): Int {
                val o = other as Task
                return if (at != o.at) at.compareTo(o.at) else n.compareTo(o.n)
            }

            override fun getDelay(unit: TimeUnit) = unit.convert(at - now, TimeUnit.MILLISECONDS)

            override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
                if (done || cancelled) return false
                cancelled = true
                return true
            }

            override fun isCancelled() = cancelled

            override fun isDone() = done || cancelled

            override fun get() {}

            override fun get(timeout: Long, unit: TimeUnit) {}
        }

        fun advance(ms: Long) {
            val end = now + ms
            while (true) {
                val t = tasks.peek()?.takeIf { it.at <= end } ?: break
                tasks.poll()
                now = t.at
                t.fire()
            }
            now = end
        }

        override fun execute(command: Runnable) {
            schedule(command, 0, TimeUnit.MILLISECONDS)
        }

        override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> =
            Task(now + unit.toMillis(delay), seq++, command).also { tasks += it }

        override fun <V> schedule(callable: Callable<V>, delay: Long, unit: TimeUnit): ScheduledFuture<V> = throw UnsupportedOperationException()

        override fun scheduleAtFixedRate(command: Runnable, initialDelay: Long, period: Long, unit: TimeUnit): ScheduledFuture<*> =
            throw UnsupportedOperationException()

        override fun scheduleWithFixedDelay(command: Runnable, initialDelay: Long, delay: Long, unit: TimeUnit): ScheduledFuture<*> =
            throw UnsupportedOperationException()

        override fun shutdown() {}

        override fun shutdownNow(): MutableList<Runnable> = mutableListOf()

        override fun isShutdown() = false

        override fun isTerminated() = false

        override fun awaitTermination(timeout: Long, unit: TimeUnit) = false
    }

    private companion object {
        const val BODY = "[00:01.00]one\n[00:03.00]two\n"
        val LINES = listOf("[00:01.00]one", "[00:03.00]two")
    }
}
