package net.seilent.funeplayer.engine

import net.seilent.funekit.artist.Http
import net.seilent.funekit.artist.Response
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

class FakeHttp : Http {
    val posts = CopyOnWriteArrayList<String>()

    @Volatile
    var offline = false

    @Volatile
    var broken: RuntimeException? = null

    override fun get(url: String, headers: Map<String, String>): Response {
        broken?.let { throw it }
        if (offline) throw IOException("offline")
        if (url.endsWith("/1/validate-token")) {
            if (headers["Authorization"] == "Token throws") throw Exception("threw")
            val ok = headers["Authorization"] == "Token good"
            return json(if (ok) """{"valid":true,"user_name":"brook"}""" else """{"valid":false}""")
        }
        return Response(404, ByteArray(0))
    }

    override fun post(url: String, headers: Map<String, String>, body: ByteArray): Response {
        broken?.let { throw it }
        if (offline) throw IOException("offline")
        val text = String(body, Charsets.UTF_8)
        posts += text
        return when {
            "method=auth.getToken" in text -> json("""{"token":"t0k"}""")
            "method=auth.getSession" in text -> json("""{"session":{"name":"aster","key":"sk1"}}""")
            url.endsWith("/1/submit-listens") -> json("""{"status":"ok"}""")
            else -> json("{}")
        }
    }

    private fun json(s: String) = Response(200, s.toByteArray(Charsets.UTF_8))
}
