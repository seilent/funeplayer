package net.seilent.funeplayer.engine

import net.seilent.funekit.artist.Fetch
import net.seilent.funekit.artist.Http
import net.seilent.funekit.artist.Response
import java.io.IOException
import java.net.URI

class FetchRefused(val host: String) : IOException("fetch not offered: $host")

class OfferedHttp(private val http: Http, private val on: () -> Boolean, private val log: (String) -> Unit) : Http {
    override fun get(url: String, headers: Map<String, String>): Response = open(url) { http.get(url, headers) }

    override fun get(url: String, headers: Map<String, String>, fetch: Fetch): Response = open(url) { http.get(url, headers, fetch) }

    override fun post(url: String, headers: Map<String, String>, body: ByteArray): Response = open(url) { http.post(url, headers, body) }

    override fun download(url: String, headers: Map<String, String>, sink: (Int, ByteArray, Int) -> Boolean): Response =
        open(url) { http.download(url, headers, sink) }

    override fun download(url: String, headers: Map<String, String>, fetch: Fetch, sink: (Int, ByteArray, Int) -> Boolean): Response =
        open(url) { http.download(url, headers, fetch, sink) }

    private inline fun open(url: String, call: () -> Response): Response {
        if (on()) return call()
        val host = runCatching { URI(url).host }.getOrNull().orEmpty()
        log("fetch not offered $host")
        throw FetchRefused(host)
    }
}
