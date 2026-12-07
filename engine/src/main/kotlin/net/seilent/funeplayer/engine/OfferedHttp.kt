package net.seilent.funeplayer.engine

import net.seilent.funekit.artist.Fetch
import net.seilent.funekit.artist.Http
import net.seilent.funekit.artist.HttpRun
import net.seilent.funekit.artist.Response
import java.io.IOException
import java.net.URI

class FetchRefused(val host: String) : IOException("fetch not offered: $host")

class OfferedHttp(private val http: Http, private val on: () -> Boolean, private val log: (String) -> Unit) : Http {
    override fun get(url: String, headers: Map<String, String>, run: HttpRun?): Response = open(url) { http.get(url, headers, run) }

    override fun get(url: String, headers: Map<String, String>, fetch: Fetch, run: HttpRun?): Response = open(url) { http.get(url, headers, fetch, run) }

    override fun post(url: String, headers: Map<String, String>, body: ByteArray, run: HttpRun?): Response = open(url) { http.post(url, headers, body, run) }

    override fun download(url: String, headers: Map<String, String>, run: HttpRun?, sink: (Int, ByteArray, Int) -> Boolean): Response =
        open(url) { http.download(url, headers, run, sink) }

    override fun download(url: String, headers: Map<String, String>, fetch: Fetch, run: HttpRun?, sink: (Int, ByteArray, Int) -> Boolean): Response =
        open(url) { http.download(url, headers, fetch, run, sink) }

    private inline fun open(url: String, call: () -> Response): Response {
        if (on()) return call()
        val host = runCatching { URI(url).host }.getOrNull().orEmpty()
        log("fetch not offered $host")
        throw FetchRefused(host)
    }
}
