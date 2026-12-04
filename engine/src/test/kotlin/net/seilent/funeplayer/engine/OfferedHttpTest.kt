package net.seilent.funeplayer.engine

import net.seilent.funekit.artist.Fetch
import net.seilent.funekit.artist.Http
import net.seilent.funekit.artist.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfferedHttpTest {
    private class Recording : Http {
        val calls = mutableListOf<String>()

        override fun get(url: String, headers: Map<String, String>): Response = took("get $url")

        override fun get(url: String, headers: Map<String, String>, fetch: Fetch): Response = took("get fetch $url")

        override fun post(url: String, headers: Map<String, String>, body: ByteArray): Response = took("post $url")

        override fun download(url: String, headers: Map<String, String>, sink: (Int, ByteArray, Int) -> Boolean): Response = took("download $url")

        override fun download(url: String, headers: Map<String, String>, fetch: Fetch, sink: (Int, ByteArray, Int) -> Boolean): Response =
            took("download fetch $url")

        private fun took(call: String): Response {
            calls += call
            return Response(200, ByteArray(0))
        }
    }

    @Test
    fun eachCallIsRefusedAndLoggedWhileFetchIsNotOfferedAndPassesWhileItIs() {
        val inner = Recording()
        val lines = mutableListOf<String>()
        var on = false
        val h = OfferedHttp(inner, { on }, { lines += it })
        val calls = listOf<(Http) -> Response>(
            { it.get(URL, emptyMap()) },
            { it.get(URL, emptyMap(), Fetch(maxBytes = 10)) },
            { it.post(URL, emptyMap(), ByteArray(0)) },
            { it.download(URL, emptyMap()) { _, _, _ -> true } },
            { it.download(URL, emptyMap(), Fetch(maxBytes = 10)) { _, _, _ -> true } },
        )
        val refused = calls.map { c -> runCatching { c(h) }.exceptionOrNull() }
        assertEquals("the inner records nothing while fetch is not offered", emptyList<String>(), inner.calls)
        assertEquals(List(5) { "fetch not offered: musicbrainz.org" }, refused.map { (it as? FetchRefused)?.message })
        assertTrue("no log line holds the query", lines.none { "api_key" in it })
        assertEquals(List(5) { "fetch not offered musicbrainz.org" }, lines)
        on = true
        for (c in calls) c(h)
        assertEquals(listOf("get $URL", "get fetch $URL", "post $URL", "download $URL", "download fetch $URL"), inner.calls)
    }

    private companion object {
        const val URL = "https://musicbrainz.org/ws/2/artist?query=x&api_key=k"
    }
}
