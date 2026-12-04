package net.seilent.funeplayer

import android.content.Context
import net.seilent.funekit.artist.ArtBlocks
import net.seilent.funekit.artist.ArtCache
import net.seilent.funekit.artist.AwtCodec
import net.seilent.funekit.artist.Clock
import net.seilent.funekit.artist.Http
import net.seilent.funekit.artist.Sources
import net.seilent.funekit.artist.TEST_AGENT
import net.seilent.funekit.artist.Wikimedia
import net.seilent.funeplayer.engine.Photos
import net.seilent.funeplayer.wire.ArtSource
import net.seilent.funeplayer.youtube.YouTubeArt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ArtExtensionsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val asked = CopyOnWriteArrayList<String>()
    private val http = Http { url, _ ->
        asked += url
        throw AssertionError("a request reached the network: $url")
    }
    private val exec = Executors.newSingleThreadExecutor()
    private val acts = Executors.newSingleThreadExecutor()

    @After
    fun stop() {
        exec.shutdownNow()
        acts.shutdownNow()
    }

    @Test
    fun theYouTubeCopyGivesItsRowAfterFanartTvAndBlocksByItsImageId() {
        val ext = artExtensions {}
        assertEquals("the extensions are the youtube copy", listOf(YouTubeArt.SOURCE), ext.map { it.source })
        assertEquals(listOf(YouTubeArt.SOURCE, YouTubeArt.SEARCH), ext.single().sections)
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val photos = Photos(
            http, AwtCodec(), tmp.newFolder("files"), { TEST_AGENT }, prefs, Clock.SYSTEM, System::currentTimeMillis, { true }, { true },
            exec, acts, { null }, {}, extensions = ext,
        )
        val rows = photos.state().view.sources
        assertEquals(listOf(Sources.FANART_TV, YouTubeArt.SOURCE, Wikimedia.SOURCE, Sources.DEEZER), rows.map { it.id })
        assertEquals("the youtube row sits after fanart.tv, on", ArtSource(YouTubeArt.SOURCE, YouTubeArt.SOURCE, true), rows[1])
        photos.art.cache.putHit(ArtCache.Entry("name:a", "A", null, YouTubeArt.SOURCE, null, IMAGE, 5), byteArrayOf(1))
        val ref = checkNotNull(photos.ref("A", null))
        assertEquals(Photos.BLOCKED, photos.block(ref.id, false))
        assertEquals(
            "a youtube block records the extension's image id",
            listOf(IMAGE.substringBefore('=')),
            photos.art.blocks.records().filterIsInstance<ArtBlocks.Block>().map { it.id },
        )
        assertTrue("no case reaches the network", asked.isEmpty())
    }

    private companion object {
        const val PREFS = "photo"
        const val IMAGE = "https://yt3.ggpht.com/abc=s900"
    }
}
