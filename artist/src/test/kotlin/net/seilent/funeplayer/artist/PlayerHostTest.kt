package net.seilent.funeplayer.artist

import net.seilent.funekit.artist.Http
import net.seilent.funekit.artist.Listen
import net.seilent.funekit.artist.ListenBrainz
import net.seilent.funekit.artist.RateLimiter
import net.seilent.funekit.artist.Response
import net.seilent.funekit.artist.Sent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerHostTest {
    @Test
    fun fanartTvIsOffByDefaultInTheMeasuredOrder() {
        val s = PlayerHost.SOURCES
        assertEquals(listOf("fanarttv", "commons", "deezer"), PlayerHost.ORDER)
        assertEquals(PlayerHost.ORDER, s.order)
        assertEquals(setOf("commons", "deezer"), s.enabled)
        assertEquals(listOf("commons", "deezer"), s.ordered)
        assertEquals(listOf("commons", "deezer"), s.copy(fanartTvKey = "k").ordered)
        assertEquals(listOf("fanarttv", "commons", "deezer"), s.copy(fanartTv = true, fanartTvKey = "k").ordered)
    }

    @Test
    fun everySourceInTheOrderTurnsOnAndFanartTvTakesItsKey() {
        val all = PlayerHost.sources(PlayerHost.ORDER.toSet(), listOf("deezer", "fanarttv", "commons"), "k")
        assertEquals(listOf("deezer", "fanarttv", "commons"), all.ordered)
        assertEquals("k", all.fanartTvKey)
        assertEquals(listOf("deezer", "commons"), PlayerHost.sources(PlayerHost.ORDER.toSet(), listOf("deezer", "fanarttv", "commons"), "").ordered)
        assertEquals(setOf("commons"), PlayerHost.sources(setOf("commons", "theaudiodb"), PlayerHost.ORDER, "").enabled)
    }

    @Test
    fun aStoredOrderKeepsItsIdsFirstAndTheBaseOrderFillsTheRest() {
        assertEquals(PlayerHost.ORDER, PlayerHost.order(null))
        assertEquals(listOf("deezer", "commons", "fanarttv"), PlayerHost.order("deezer, commons"))
        assertEquals(listOf("deezer", "fanarttv", "commons"), PlayerHost.order("theaudiodb, deezer, discogs"))
    }

    @Test
    fun theAgentNamesFuneplayerAndItsVersion() {
        val a = PlayerHost.agent("0.1.0")
        assertEquals("funeplayer/0.1.0 (https://github.com/seilent/funeplayer)", a.userAgent)
        assertEquals("funeplayer/0.1.0 (https://github.com/seilent/funeplayer)", a.artUserAgent)
        assertEquals("funeplayer", a.player)
        assertEquals("funeplayer", a.client)
        assertEquals("0.1.0", a.version)
    }

    @Test
    fun aListenBrainzSubmitCarriesTheAgent() {
        val agents = ArrayList<String?>()
        val bodies = ArrayList<String>()
        val http = object : Http {
            override fun get(url: String, headers: Map<String, String>) = Response(404, ByteArray(0))

            override fun post(url: String, headers: Map<String, String>, body: ByteArray): Response {
                agents += headers["User-Agent"]
                bodies += String(body, Charsets.UTF_8)
                return Response(200, "{\"status\":\"ok\"}".toByteArray(Charsets.UTF_8))
            }
        }
        val a = PlayerHost.agent("0.1.0")
        val r = ListenBrainz(http, a.userAgent, RateLimiter(0) { 0L }, {}, ListenBrainz.BASE, a).submit("tok", listOf(Listen(1_800_000_000, "A", "T")))
        assertEquals(Sent.OK, r)
        assertEquals(listOf<String?>(a.userAgent), agents)
        assertTrue(bodies.single(), "\"media_player\":\"funeplayer\",\"submission_client\":\"funeplayer\",\"submission_client_version\":\"0.1.0\"" in bodies.single())
    }
}
