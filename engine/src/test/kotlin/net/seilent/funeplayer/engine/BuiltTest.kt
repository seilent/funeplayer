package net.seilent.funeplayer.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class BuiltTest {
    private val logged = mutableListOf<String>()
    private val built = Built<String> { m, _ -> synchronized(logged) { logged += m } }

    @Test
    fun aCallbackKeptBeforeTheValueRunsOnceAtTheSet() {
        val seen = mutableListOf<String>()
        built.on { seen += it }
        assertEquals(emptyList<String>(), seen)
        built.set("a")
        built.set("b")
        assertEquals(listOf("a"), seen)
        assertEquals("a", built.get())
    }

    @Test
    fun aCallbackAfterTheValueRunsAtOnce() {
        built.set("a")
        val seen = mutableListOf<String>()
        built.on { seen += it }
        assertEquals(listOf("a"), seen)
    }

    @Test
    fun aCallbackRacingTheSetRunsExactlyOnce() {
        repeat(200) {
            val b = Built<String> { _, _ -> }
            val runs = AtomicInteger()
            val go = CountDownLatch(1)
            val t1 = thread { go.await(); b.on { runs.incrementAndGet() } }
            val t2 = thread { go.await(); b.set("a") }
            go.countDown()
            t1.join()
            t2.join()
            assertEquals(1, runs.get())
        }
    }

    @Test
    fun aThrowingCallbackIsLoggedAndTheOthersRun() {
        val seen = mutableListOf<String>()
        built.on { throw IllegalStateException("x") }
        built.on { seen += it }
        built.set("a")
        assertEquals(listOf("a"), seen)
        assertEquals(listOf("built callback failed"), logged)
    }

    @Test
    fun noCallbackRunsUnderTheLock() {
        fun outside(): Boolean {
            val read = CountDownLatch(1)
            val t = thread { built.get(); read.countDown() }
            val ok = read.await(5, TimeUnit.SECONDS)
            if (ok) t.join()
            return ok
        }
        var before = false
        built.on { before = outside() }
        built.set("a")
        assertTrue(before)
        var after = false
        built.on { after = outside() }
        assertTrue(after)
        val nested = CountDownLatch(1)
        built.on { built.on { nested.countDown() } }
        assertTrue(nested.await(5, TimeUnit.SECONDS))
    }
}
