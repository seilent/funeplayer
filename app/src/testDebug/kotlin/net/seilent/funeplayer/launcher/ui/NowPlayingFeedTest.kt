package net.seilent.funeplayer.launcher.ui

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.kit.np.NpLayout
import net.seilent.funekit.scale
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.api.Favorites
import net.seilent.funekit.api.Library
import net.seilent.funekit.api.LibraryView
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.Lyrics
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funekit.screens.host.NowPlayingFeed
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.nowplaying.NowPlayingModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class NowPlayingFeedTest {
    @get:Rule
    val rule = createComposeRule()

    private val none = Insets(0, 0, 0, 0)
    private val s = scale(Window(V1_W, V1_H, SDK, none, none, none, none, none), Nav.None, Surface.NowPlaying)
    private val fake = frozenFake(FakeSet.Demo)
    private val arts = AtomicInteger()
    private val hearts = AtomicInteger()
    private val lyricRevision = MutableStateFlow(0L)

    private val library = object : Library by fake.library {
        override fun view(): LibraryView {
            val v = fake.library.view()
            return object : LibraryView by v {
                override suspend fun art(ref: ArtRef, maxSide: Int): ByteArray? {
                    if (arts.incrementAndGet() == FAIL_AT) throw IOException("read failed")
                    return v.art(ref, maxSide)
                }
            }
        }
    }

    private val favorites = object : Favorites by fake.favorites {
        override suspend fun has(track: Long): Boolean {
            if (hearts.incrementAndGet() == 1) throw IOException("read failed")
            return fake.favorites.has(track)
        }
    }

    private val lyrics = object : Lyrics by fake.lyrics {
        override val revision: StateFlow<Long> = lyricRevision

        override suspend fun lyrics(track: Long): String? = if (lyricRevision.value > 0) LYRIC else null
    }

    private val src = MusicSource(library, fake.player, fake.quickplay, favorites, fake.playlists, lyrics)

    private fun withArt(n: Int): List<Long> = runBlocking {
        val v = fake.library.view()
        v.page(Listing.Songs, 0, SONGS).rows.filter { v.artRef(it.id) != null }.map { it.id }.distinctBy { v.artRef(it) }.take(n)
    }

    private fun keyed(np: NowPlayingModel, track: Long) = (np.artKey as? List<*>)?.firstOrNull() == track

    private fun next(np: NowPlayingModel, track: Long) {
        runBlocking { fake.player.play(listOf(track), 0, 0) }
        rule.waitUntil(WAIT_MS) { np.shownAt(LATER).track == track }
        rule.runOnIdle {
            np.stepTo(LATER)
            Snapshot.sendApplyNotifications()
        }
        rule.waitUntil(WAIT_MS) { np.shown.track == track }
    }

    @Test
    fun aFailedArtReadClearsTheLastCoverLeavesTheKeyUnsetAndTheNextKeyReadsItAndALyricsRevisionLightsTheMark() {
        val (a, b, c) = withArt(3)
        runBlocking { fake.player.play(listOf(a), 0, 0) }
        val np = NowPlayingModel()
        val g = NpLayout(s)
        rule.setContent { NowPlayingFeed(np, g, src, null, log = {}) { 0L } }
        rule.waitUntil(WAIT_MS) { np.shown.track == a && keyed(np, a) && hearts.get() >= 1 }
        rule.waitForIdle()
        assertEquals(1, arts.get())
        assertFalse(np.favorite)
        assertFalse(np.mark)
        val last = ImageBitmap(1, 1)
        rule.runOnIdle { np.art = last }

        next(np, b)
        rule.waitUntil(WAIT_MS) { arts.get() >= 2 && np.art == null }
        rule.waitForIdle()
        assertNull(np.art)
        assertNull(np.artKey)

        next(np, c)
        rule.waitUntil(WAIT_MS) { keyed(np, c) }
        assertEquals(3, arts.get())

        lyricRevision.value = 1
        rule.waitUntil(WAIT_MS) { np.mark }
        assertTrue(np.mark)
    }

    private companion object {
        const val SDK = 35
        const val V1_W = 240
        const val V1_H = 320
        const val SONGS = 200
        const val WAIT_MS = 5_000L
        const val LATER = 60_000L
        const val FAIL_AT = 2
        const val LYRIC = "[00:01.00]line"
    }
}
