package net.seilent.funeplayer.engine

import android.app.Application
import net.seilent.funekit.artist.UrlHttp
import org.robolectric.TestLifecycleApplication
import java.io.IOException
import java.lang.reflect.Method
import java.util.concurrent.CopyOnWriteArrayList

class TestApp : Application(), TestLifecycleApplication {
    override fun beforeTest(method: Method) {
        blocked.clear()
        UrlHttp.open = {
            blocked += "$it on ${Thread.currentThread().name}"
            throw IOException("tests never reach the network: $it")
        }
    }

    override fun prepareTest(test: Any) {}

    override fun afterTest(method: Method) {
        if (blocked.isNotEmpty()) throw AssertionError("${method.name} opened the network: ${blocked.distinct()}")
    }

    companion object {
        val blocked = CopyOnWriteArrayList<String>()
    }
}
