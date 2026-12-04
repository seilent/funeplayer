package net.seilent.funeplayer.engine

import net.seilent.funekit.artist.Http
import net.seilent.funekit.artist.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class OfferSeamTest {
    private fun blocked(t: Thread): Boolean {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S)
        while (t.state != Thread.State.BLOCKED) {
            if (!t.isAlive || System.nanoTime() > until) return false
            Thread.sleep(1)
        }
        return true
    }

    @Test
    fun aChangeBeforeTheBuildDoesNothingAndTheBuildReadsTheAnswersOfThatMoment() {
        val host = FakeOffers()
        val seam = OfferSeam { host }
        seam.changed()
        host.usbOn = false
        val g = seam.build { seam.open(true, HTTP) {} }
        assertEquals(3, g.mask())
    }

    @Test
    fun aChangeDuringTheBuildWaitsAndTheBoundCoreGetsTheFreshMask() {
        val host = FakeOffers()
        val seam = OfferSeam { host }
        val masks = CopyOnWriteArrayList<Int>()
        val inside = CountDownLatch(1)
        val go = CountDownLatch(1)
        val builder = Thread {
            seam.build {
                seam.open(true, HTTP) {}
                inside.countDown()
                go.await(WAIT_S, TimeUnit.SECONDS)
                seam.bind({ masks += it; true }, {})
            }
        }
        builder.start()
        assertTrue(inside.await(WAIT_S, TimeUnit.SECONDS))
        host.usbOn = false
        val changer = Thread { seam.changed() }
        changer.start()
        assertTrue("a change during the build waits on the seam", blocked(changer))
        go.countDown()
        builder.join()
        changer.join()
        assertEquals("the bound core gets the fresh mask", listOf(3), masks)
    }

    @Test
    fun twoChangesNeverOverlapAndTheLastReadReachesTheCoreLast() {
        val host = FakeOffers()
        val seam = OfferSeam { host }
        val calls = CopyOnWriteArrayList<String>()
        val entered = CountDownLatch(1)
        val go = CountDownLatch(1)
        seam.build {
            seam.open(true, HTTP) {}
            seam.bind({ m ->
                calls += "in $m"
                if (m == 3) {
                    entered.countDown()
                    go.await(WAIT_S, TimeUnit.SECONDS)
                }
                calls += "out $m"
                true
            }, {})
        }
        host.usbOn = false
        val first = Thread { seam.changed() }
        first.start()
        assertTrue(entered.await(WAIT_S, TimeUnit.SECONDS))
        host.usbOn = true
        val second = Thread { seam.changed() }
        second.start()
        assertTrue("the second change waits on the seam while the first is inside the core", blocked(second))
        go.countDown()
        first.join()
        second.join()
        assertEquals("the second enters the core after the first leaves, with the last read", listOf("in 3", "out 3", "in 7", "out 7"), calls)
    }

    @Test
    fun answersChangedBetweenOpenAndBindReachTheCoreAtBind() {
        val host = FakeOffers()
        val seam = OfferSeam { host }
        val masks = mutableListOf<Int>()
        seam.build {
            seam.open(true, HTTP) {}
            host.usbOn = false
            seam.bind({ masks += it; true }, {})
        }
        assertEquals("the core gets the answers changed before bind", listOf(3), masks)
    }

    @Test
    fun aChangeOnTheBuildsOwnThreadBetweenOpenAndBindIsPushedAtBind() {
        val host = FakeOffers()
        val seam = OfferSeam { host }
        val masks = mutableListOf<Int>()
        val sets = mutableListOf<OfferSet>()
        seam.build {
            val g = seam.open(true, HTTP) {}
            host.usbOn = false
            seam.changed()
            assertFalse(g.usbDirect())
            seam.bind({ masks += it; true }, { sets += it })
        }
        assertEquals("bind pushes the reentrant change's mask", listOf(3), masks)
        assertEquals("the consumer gets the set bind pushed", listOf(OfferSet(true, false, true)), sets)
    }

    private companion object {
        const val WAIT_S = 5L
        val HTTP = Http { _, _ -> Response(200, ByteArray(0)) }
    }
}
