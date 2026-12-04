package net.seilent.funeplayer.engine

import net.seilent.funekit.artist.UrlHttp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NetGuardTest {
    @Test
    fun everyAndroidTestStopsAtTheConnectionSeam() {
        val e = runCatching { UrlHttp().get("https://ws.audioscrobbler.com/2.0/", emptyMap()) }.exceptionOrNull()
        assertTrue(e is IOException && e.message.orEmpty().startsWith("tests never reach the network"))
        assertEquals(1, TestApp.blocked.size)
        TestApp.blocked.clear()
    }
}
