package net.seilent.funeplayer

import net.seilent.funekit.artist.Http
import net.seilent.funekit.artist.TEST_AGENT
import net.seilent.funeplayer.engine.Engines
import net.seilent.funeplayer.netease.NeMix
import net.seilent.funeplayer.youtube.YouTubeArt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowApplication

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class FlavorTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val app = RuntimeEnvironment.getApplication() as FuneApp

    private val http = Http { url, _ -> throw AssertionError("a request reached the network: $url") }

    @After
    fun clear() {
        Engines.second = null
        Engines.extensions = null
    }

    @Test
    fun thePlayerProcessGetsTheNetEaseSourceAndTheYouTubeArt() {
        assertNull("premise: no second lyric source is set", Engines.second)
        assertNull("premise: no art extensions are set", Engines.extensions)
        ShadowApplication.setProcessName("${app.packageName}:player")
        app.onCreate()
        val second = Engines.second
        assertNotNull("the player process gets a second lyric source", second)
        assertEquals("the second source is the NetEase mix", NeMix.VERSION, second!!(tmp.newFolder("lyrics"), http, TEST_AGENT.userAgent, { true }, {}).version)
        val ext = Engines.extensions
        assertNotNull("the player process gets the art extensions", ext)
        assertEquals("the extensions are the youtube copy", listOf(YouTubeArt.SOURCE), ext!!({}).map { it.source })
    }

    @Test
    fun theMainProcessGetsNoSecondSourceAndNoExtension() {
        assertNull("premise: no second lyric source is set", Engines.second)
        assertNull("premise: no art extensions are set", Engines.extensions)
        ShadowApplication.setProcessName(app.packageName)
        Flavor.install(app)
        assertNull("the main process gets no second lyric source", Engines.second)
        assertNull("the main process gets no art extensions", Engines.extensions)
    }
}
