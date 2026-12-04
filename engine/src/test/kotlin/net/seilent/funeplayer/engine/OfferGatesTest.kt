package net.seilent.funeplayer.engine

import net.seilent.funekit.artist.Http
import net.seilent.funekit.artist.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OfferGatesTest {
    @Test
    fun theMaskAndTheGatesReadOneSnapshotWithTheBuildFlag() {
        val host = FakeOffers(usbDirect = false)
        val on = OfferGates(true, HTTP, {}, host)
        assertEquals(3, on.mask())
        assertTrue(on.bitPerfect())
        assertFalse(on.usbDirect())
        val off = OfferGates(false, HTTP, {}, host)
        assertEquals(1, off.mask())
        assertFalse(off.bitPerfect())
        host.usbOn = true
        host.bitPerfectOn = false
        assertEquals(3, on.mask())
        assertFalse(on.usbDirect())
    }

    @Test
    fun aRemovalPushesTheCoreThenClosesAndAnAdditionOpensThenPushes() {
        val host = FakeOffers()
        val lines = mutableListOf<String>()
        val g = OfferGates(true, HTTP, { lines += it }, host)
        val cores = mutableListOf<String>()
        val sets = mutableListOf<String>()
        var takes = true
        fun gates() = "usb ${g.usbDirect()} fetch ${g.fetching()}"
        g.bind({ m ->
            cores += "$m at ${gates()}"
            takes
        }, { s -> sets += "usb ${s.usb} fetch ${s.fetch} at ${gates()}" })
        host.usbOn = false
        g.change(host)
        assertEquals("the core gets 3 while usb direct is still open", listOf("3 at usb true fetch true"), cores)
        assertEquals("usb direct is closed at the consumer", listOf("usb false fetch true at usb false fetch true"), sets)
        cores.clear()
        sets.clear()
        host.usbOn = true
        g.change(host)
        assertEquals("usb direct is open at the core's 7", listOf("7 at usb true fetch true"), cores)
        assertEquals(listOf("usb true fetch true at usb true fetch true"), sets)
        cores.clear()
        sets.clear()
        host.fetchOn = false
        g.change(host)
        assertEquals("a fetch only change calls no core", emptyList<String>(), cores)
        assertEquals("fetch is closed at the consumer", listOf("usb true fetch false at usb true fetch false"), sets)
        sets.clear()
        host.usbOn = false
        host.fetchOn = true
        g.change(host)
        assertEquals("the core gets 3 with fetch still closed", listOf("3 at usb true fetch false"), cores)
        assertEquals(
            "the removal reaches the consumer closed, then the addition open",
            listOf("usb false fetch false at usb false fetch false", "usb false fetch true at usb false fetch true"),
            sets,
        )
        host.usbOn = true
        g.change(host)
        takes = false
        host.usbOn = false
        g.change(host)
        assertEquals(listOf("offers: the core did not take 3"), lines)
        assertFalse(g.usbDirect())
    }

    @Test
    fun withFetchOffTheFetchHttpRefusesAndThePlainOnePasses() {
        val calls = mutableListOf<String>()
        val inner = Http { url, _ ->
            calls += url
            Response(200, ByteArray(0))
        }
        val g = OfferGates(true, inner, {}, FakeOffers(fetch = false))
        assertEquals(200, g.plain.get(URL, emptyMap()).code)
        assertThrows(FetchRefused::class.java) { g.fetch.get(URL, emptyMap()) }
        assertEquals(listOf(URL), calls)
        assertFalse(g.fetching())
    }

    private companion object {
        const val URL = "https://musicbrainz.org/ws/2/artist?query=x"
        val HTTP = Http { _, _ -> Response(200, ByteArray(0)) }
    }
}
