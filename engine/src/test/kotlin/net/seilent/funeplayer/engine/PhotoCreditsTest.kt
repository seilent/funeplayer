package net.seilent.funeplayer.engine

import android.content.Context
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.api.ScrobbleView
import net.seilent.funekit.artist.ArtCache
import net.seilent.funekit.artist.AwtCodec
import net.seilent.funekit.artist.Clock
import net.seilent.funekit.artist.Credit
import net.seilent.funekit.artist.Http
import net.seilent.funekit.artist.Sources
import net.seilent.funekit.artist.TEST_AGENT
import net.seilent.funekit.artist.Wikimedia
import net.seilent.funeplayer.wire.Answer
import net.seilent.funeplayer.wire.Call
import net.seilent.funeplayer.wire.Item
import net.seilent.funeplayer.wire.PhotoCredit
import net.seilent.funeplayer.wire.Query
import net.seilent.funeplayer.wire.Reply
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
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PhotoCreditsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val lines = CopyOnWriteArrayList<String>()
    private val pool = Executors.newSingleThreadExecutor()
    private val photos by lazy {
        Photos(
            Http { url, _ -> throw IOException("no network: $url") }, AwtCodec(), tmp.newFolder("files"), { TEST_AGENT },
            RuntimeEnvironment.getApplication().getSharedPreferences(PREFS, Context.MODE_PRIVATE), Clock.SYSTEM, { 0L }, { true }, { true }, pool, pool, { null }, {}, { lines += it },
        )
    }

    @Volatile
    private var card = CardCredits(emptyList(), emptyList())

    @After
    fun stop() {
        pool.shutdownNow()
    }

    private fun stopped(): ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor().also { it.shutdown() }

    private fun features(): Features = Features(
        Stub(), { _, _ -> Plays(0, false, emptyList()) }, { throw IOException("no scrobbles") }, { ScrobbleView() }, { _, _ -> true },
        { false }, { false }, {}, { PlayerLyrics.Found.Miss }, LyricBreakers(), { PlayerLyrics.Found.Miss }, stopped(), stopped(), { 0L }, { 0L }, log = { lines += it }, photos = photos,
    )

    private fun credits(f: Features, offset: Int, count: Int) = f.query(1, Query.Credits(offset, count)) as Answer.Credits

    @Test
    fun cardAndCommonsCreditsComeByNameAndADeezerPhotoHasNone() {
        val f = features()
        photos.art.cache.putHit(
            ArtCache.Entry("name:utada hikaru", "Utada Hikaru", null, Wikimedia.SOURCE, Credit("Jane Doe", "CC BY 4.0", PAGE), "https://upload.wikimedia.org/a.jpg", 5),
            byteArrayOf(1),
        )
        photos.art.cache.putHit(ArtCache.Entry("name:ado", "Ado", null, Sources.DEEZER, null, "https://cdn-images.dzcdn.net/a.jpg", 6), byteArrayOf(2))
        card = CardCredits(listOf(CardCredit("Mika", "commons", "Mika Smith"), CardCredit("aiko", "deezer", "Card Aiko")), listOf(PhotoStore(1, "source index: none")))
        val rows = listOf(
            PhotoCredit("aiko", "deezer", "Card Aiko", "", ""),
            PhotoCredit("Mika", "commons", "Mika Smith", "", ""),
            PhotoCredit("Utada Hikaru", "commons", "Jane Doe", "CC BY 4.0", PAGE),
        )
        assertEquals(Answer.Credits(0, 3, rows), credits(f, 0, 500))
        assertEquals(Answer.Credits(1, 3, rows.subList(1, 2)), credits(f, 1, 1))
        assertEquals(Answer.Credits(3, 3, emptyList()), credits(f, 7, 5))
        assertEquals(Answer.Credits(0, 3, emptyList()), credits(f, -2, 0))
        assertTrue(lines.contains("photo store r1: source index: none"))
    }

    private inner class Stub : Native {
        override fun listen(sink: (NativeEvent) -> Unit) {}

        override fun post(id: Long, call: Call) {}

        override fun duck(on: Boolean) {}

        override fun state(): PlayerState = PlayerState()

        override fun items(): List<Item> = listOf(Item.Generation(1, true))

        override fun query(generation: Long, query: Query): Answer = Answer.Text(null)

        override fun art(generation: Long, ref: ArtRef, maxSide: Int): ArtFile? = null

        override fun photoCredits(): CardCredits = card
    }

    private companion object {
        const val PAGE = "https://commons.wikimedia.org/wiki/File:Hikaru_Utada.jpg"
        const val PREFS = "photo"
    }
}
