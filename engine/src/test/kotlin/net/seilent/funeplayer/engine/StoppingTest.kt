package net.seilent.funeplayer.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class StoppingTest {
    private val lines = CopyOnWriteArrayList<Pair<String, Throwable>>()
    private val log: (String, Throwable) -> Unit = { m, e -> lines += m to e }

    private fun stopped(e: ScheduledExecutorService, thrown: Throwable) {
        assertTrue(e.awaitTermination(WAIT_S, TimeUnit.SECONDS))
        assertEquals(listOf("t stopped"), lines.map { it.first })
        assertSame(thrown, lines.single().second)
        assertTrue(e.isShutdown)
        assertThrows(RejectedExecutionException::class.java) { e.execute {} }
        lines.clear()
    }

    @Test
    fun aTaskThatThrowsStopsItsExecutorWithItsLine() {
        val now = IllegalStateException("now")
        val once = stopping("t", log)
        once.execute { throw now }
        stopped(once, now)

        val later = IllegalStateException("later")
        val delayed = stopping("t", log)
        delayed.schedule(Runnable { throw later }, 1, TimeUnit.MILLISECONDS)
        stopped(delayed, later)

        val second = IllegalStateException("second")
        val runs = AtomicInteger()
        val periodic = stopping("t", log)
        periodic.scheduleWithFixedDelay({ if (runs.incrementAndGet() == 2) throw second }, 0, 1, TimeUnit.MILLISECONDS)
        stopped(periodic, second)
        assertEquals(2, runs.get())
    }

    @Test
    fun aStoppedExecutorRunsWhatIsDueAndDropsWhatIsLater() {
        val e = stopping("t", log)
        val hold = CountDownLatch(1)
        val ran = AtomicBoolean()
        val broken = IllegalStateException("broken")
        e.execute { hold.await(WAIT_S, TimeUnit.SECONDS) }
        e.execute { throw broken }
        e.execute { ran.set(true) }
        val later = e.schedule(Runnable { ran.set(false) }, LATER_S, TimeUnit.SECONDS)
        hold.countDown()
        assertTrue(e.awaitTermination(WAIT_S, TimeUnit.SECONDS))
        assertTrue("the due task ran", ran.get())
        assertTrue("the later task is cancelled", later.isCancelled)
        assertEquals(listOf("t stopped" to broken), lines)
    }

    @Test
    fun aVirtualMachineErrorEndsItsWorker() {
        val caught = LinkedBlockingQueue<Throwable>()
        val threads = ThreadFactory { r -> Thread(r, "t").apply { isDaemon = true; setUncaughtExceptionHandler { _, x -> caught += x } } }
        val e = stopping("t", log, threads)
        try {
            val deep = StackOverflowError()
            e.execute { throw deep }
            assertSame(deep, caught.poll(WAIT_S, TimeUnit.SECONDS))
            assertTrue(lines.isEmpty())
        } finally {
            e.shutdownNow()
        }
    }

    private companion object {
        const val WAIT_S = 5L
        const val LATER_S = 10L
    }
}
