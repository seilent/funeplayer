package net.seilent.funeplayer.engine

import android.content.Context
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.api.ScrobbleView
import net.seilent.funekit.artist.ArtCache
import net.seilent.funekit.artist.ArtPicks
import net.seilent.funekit.artist.AwtCodec
import net.seilent.funekit.artist.Backdrop
import net.seilent.funekit.artist.Codec
import net.seilent.funekit.artist.Credit
import net.seilent.funekit.artist.Crop
import net.seilent.funekit.artist.Fixtures
import net.seilent.funekit.artist.Images
import net.seilent.funekit.artist.Picture
import net.seilent.funekit.artist.Rect
import net.seilent.funekit.artist.Response
import net.seilent.funekit.artist.Size
import net.seilent.funekit.artist.Sources
import net.seilent.funekit.artist.TEST_AGENT
import net.seilent.funekit.artist.VirtualClock
import net.seilent.funekit.artist.Wikimedia
import net.seilent.funeplayer.wire.Answer
import net.seilent.funeplayer.wire.Call
import net.seilent.funeplayer.wire.Fault
import net.seilent.funeplayer.wire.Item
import net.seilent.funeplayer.wire.PhotoRef
import net.seilent.funeplayer.wire.Query
import net.seilent.funeplayer.wire.Reply
import net.seilent.funeplayer.wire.Wire
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PhotoFetchTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val clock = VirtualClock()
    private val http = Fixtures(ClassLoader.getSystemClassLoader()).also {
        it.clock = clock
        it.now = { clock.now() }
    }
    private val pool = clock.executor(1)
    private val inner = Stub()
    private val seen = CopyOnWriteArrayList<NativeEvent>()
    private val lines = CopyOnWriteArrayList<String>()
    private val targets = CopyOnWriteArrayList<String>()
    private var codec: Codec = AwtCodec()
    private var kept: String? = null
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences(PREFS, Context.MODE_PRIVATE).also {
        it.edit().putBoolean(Sources.DEEZER, false).commit()
    }

    @Volatile
    private var net = true

    @Volatile
    private var fetchOn = true

    private val files by lazy { tmp.newFolder("files") }

    private val photos by lazy {
        Photos(
            http, codec, files, { TEST_AGENT }, prefs, clock, { clock.now() }, { net }, { true }, pool, pool, { kept },
            { targets += it }, { lines += it }, browses = pool, fetching = { fetchOn },
        )
    }

    @After
    fun stop() {
        pool.shutdownNow()
    }

    private fun stopped(): ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor().also { it.shutdown() }

    private fun features(): Features = Features(
        inner, { _, _ -> Plays(0, false, emptyList()) }, { throw IOException("no scrobbles") }, { ScrobbleView() }, { _, _ -> true },
        { false }, { false }, {}, { PlayerLyrics.Found.Miss }, LyricBreakers(), stopped(), stopped(), { 0L }, { 0L }, log = { lines += it }, photos = photos,
        offered = OfferSet(true, true, fetchOn),
    ).also { it.listen { e -> seen += e } }

    private fun reply(id: Long): Reply = seen.filterIsInstance<NativeEvent.Done>().last { it.id == id }.reply

    private fun photoRevision(): Long = seen.mapNotNull { (it as? NativeEvent.Change)?.item as? Item.PhotoState }.lastOrNull()?.revision ?: -1

    private fun ask(f: Features): PhotoRef? = (f.query(1, Query.Photo(7)) as Answer.Photo).ref

    private fun named(vararg names: String) = PhotoArtists(names.mapIndexed { i, n -> PhotoArtist(n, "", i + 1L, null, "") }, emptyList())

    private fun card() = CardPhoto(0, CardTier.Artist, 700, 1_700_000_000, 3, 0xFFFF, 0xFFFF, "B", "commons", "Jane Doe")

    private fun put(name: String, source: ByteArray, at: Long) = photos.art.cache.putHit(
        ArtCache.Entry("name:${name.lowercase()}", name, null, Wikimedia.SOURCE, Credit("Jane Doe", "CC BY 4.0", PAGE), "https://upload.wikimedia.org/a.jpg", at),
        source,
    )

    private fun fetchLines() = lines.filter { it.startsWith(FETCH) }

    private fun runs(name: String) = lines.count { it == "$FETCH$name" }

    private fun drained() {
        assertEquals(0, clock.drained())
        clock.check()
    }

    @Test
    fun eachArtistInOrderTakesItsCardThenItsFetchedPhoto() {
        val f = features()
        val src = Images.jpeg(Images.photo(40, 60), 90)
        put("A", src, 5)
        inner.artists = PhotoArtists(listOf(PhotoArtist("A", "", 1, null, ""), PhotoArtist("B", "", 2, card(), "")), emptyList())
        val crc = ArtCache.sha256(src).take(8).toLong(16)
        assertEquals(PhotoRef("fetch name:a 5", crc, "A", "commons", "Jane Doe", PAGE), ask(f))
        inner.artists = PhotoArtists(listOf(PhotoArtist("A", "", 1, card(), ""), PhotoArtist("B", "", 2, card(), "")), emptyList())
        assertEquals("card r0 artist 0000000000000001 700 1700000000 65535 65535", ask(f)?.id)
        drained()
        assertTrue(http.calls.isEmpty())
        assertTrue(fetchLines().isEmpty())
    }

    @Test
    fun aFetchedPhotoDecodesAtItsBackdropSideAndCropsAtItsFace() {
        val sides = CopyOnWriteArrayList<Int>()
        val crops = CopyOnWriteArrayList<Pair<Rect, Int>>()
        val awt = AwtCodec { w, h -> w * 0.25 to h * 0.7 }
        codec = object : Codec {
            override fun bounds(bytes: ByteArray): Size? = awt.bounds(bytes)

            override fun decode(bytes: ByteArray, maxSide: Int): Picture? {
                sides += maxSide
                val p = awt.decode(bytes, maxSide) ?: return null
                return object : Picture by p {
                    override fun jpeg(crop: Rect, w: Int, h: Int, quality: Int): ByteArray {
                        crops += crop to quality
                        return p.jpeg(crop, w, h, quality)
                    }
                }
            }
        }
        put("A", Images.jpeg(Images.photo(1600, 1200), 92), 5)
        val shot = photos.render("fetch name:a 5", W, H) { false }
        assertEquals(PhotoRes.Ok, shot.res)
        assertEquals(W to H, Images.size(shot.bytes))
        assertEquals(listOf(Backdrop.side(Size(1600, 1200), Size(W, H), 2048, 4096)), sides)
        assertEquals(listOf(Crop.rect(1600, 1200, W, H, 1200 * 0.7, null) to 90), crops)
        assertEquals(PhotoRes.Stale, photos.render("fetch name:a 6", W, H) { false }.res)
        assertEquals(PhotoRes.Stale, photos.render("fetch name:z 5", W, H) { false }.res)
        assertEquals(PhotoRes.Cut, photos.render("fetch name:a 5", W, H) { true }.res)
        assertEquals(PhotoRes.None, photos.render("card r0 artist 0000000000000001 700 1 65535 65535", W, H) { false }.res)
        put("C", byteArrayOf(1, 2, 3), 5)
        assertEquals(PhotoRes.Undecodable, photos.render("fetch name:c 5", W, H) { false }.res)
    }

    @Test
    fun aPlayingArtistWithNoPhotoIsFetchedOnceAndTheNextAskGivesItsRef() {
        val f = features()
        inner.artists = named("Utada Hikaru")
        assertNull(ask(f))
        drained()
        assertEquals(listOf("${FETCH}Utada Hikaru"), fetchLines())
        assertTrue(lines.contains("photo fetched Utada Hikaru commons"))
        assertTrue(http.missing.isEmpty())
        assertEquals(Item.PhotoState(true, 1), seen.mapNotNull { (it as? NativeEvent.Change)?.item as? Item.PhotoState }.last())
        val ref = checkNotNull(ask(f))
        assertTrue(ref.id, ref.id.startsWith("fetch $UTADA "))
        assertEquals("Utada Hikaru", ref.name)
        assertEquals("commons", ref.source)
        assertEquals("Goldnrush Podcast", ref.credit)
        assertTrue(ref.crc != 0L)
        drained()
        assertEquals(1, runs("Utada Hikaru"))
    }

    @Test
    fun aCardPhotoTheSwitchOffAndNoNetworkFetchNothing() {
        val f = features()
        inner.artists = PhotoArtists(listOf(PhotoArtist("Utada Hikaru", "", 1, card(), "")), emptyList())
        assertNotNull(ask(f))
        inner.artists = named("Utada Hikaru")
        f.post(3, Call.ArtistPhoto(false))
        assertNull(ask(f))
        f.post(4, Call.ArtistPhoto(true))
        net = false
        assertNull(ask(f))
        drained()
        assertTrue(http.calls.isEmpty())
        assertEquals(listOf("photo fetch offline"), fetchLines())
    }

    @Test
    fun theSameListRunsOnceUntilACutRunIsAskedAgain() {
        val f = features()
        inner.artists = named("Radiohead")
        assertNull(ask(f))
        drained()
        assertEquals(listOf("${FETCH}Radiohead", "${FETCH}miss Radiohead"), fetchLines())
        inner.emit(NativeEvent.Change(Item.Roots(emptyList())))
        assertNull(ask(f))
        assertNull(f.photo(1, CARD, 0, 720, 1280, null))
        assertNull(f.photo(1, CARD, 0, 360, 640, null))
        assertNull(ask(f))
        drained()
        assertEquals(1, runs("Radiohead"))
        assertEquals(listOf("480x853"), targets)
        val held = http.hold(ADO_SEARCH)
        inner.artists = named("Ado")
        assertNull(ask(f))
        clock.awaitIdle()
        f.post(5, Call.ArtistPhoto(false))
        drained()
        held.release()
        assertTrue(lines.contains("photo fetch cancelled"))
        f.post(6, Call.ArtistPhoto(true))
        assertNull(ask(f))
        drained()
        assertEquals(2, runs("Ado"))
    }

    @Test
    fun withFetchNotOfferedNoRunStartsAndTheOfferTurnedOnThenOffStartsAndStopsIt() {
        fetchOn = false
        val f = features()
        put("Mira Lune", Images.jpeg(Images.photo(40, 60), 90), 5)
        assertNull(f.photo(1, CARD, 0, 720, 1280, null))
        inner.artists = named("Mira Lune")
        assertNotNull(ask(f))
        photos.onUnmetered()
        inner.artists = named("Nora Quill")
        assertNull(ask(f))
        f.online()
        drained()
        assertEquals("no request while fetch is not offered", emptyList<String>(), http.calls.toList())
        assertTrue(fetchLines().contains("photo fetch not offered"))
        val held = http.hold(QUILL_SEARCH)
        val rev = photoRevision()
        fetchOn = true
        f.offersChanged(OfferSet(true, true, true))
        assertTrue("the offer turned on asks the photo refs again", photoRevision() > rev)
        clock.awaitIdle()
        assertTrue("the offer turned on runs the asked list", http.calls.contains(QUILL_SEARCH))
        fetchOn = false
        f.offersChanged(OfferSet(true, true, false))
        held.release()
        drained()
        assertTrue("the offer turned off cancels the run", lines.contains("photo fetch cancelled"))
        assertEquals(1, runs("Nora Quill"))
    }

    @Test
    fun withFetchNotOfferedSourceListsLinksAndTilesAreRefusedAndAGalleryOfferIsNot() {
        fetchOn = false
        val f = features()
        val refused = Reply.Failed(Fault.Refused, "fetch not offered")
        f.post(3, Call.ArtBrowse("Nora Quill", null, 53, ""))
        f.post(4, Call.ArtOffer(0, -1, null, "https://musicbrainz.org/artist/$QUILL", "Nora Quill"))
        f.post(5, Call.ArtOffer(1, 0, null, null, "Nora Quill"))
        drained()
        assertEquals("a source list is refused", refused, reply(3))
        assertEquals("a link is refused", refused, reply(4))
        assertEquals("a tile is refused", refused, reply(5))
        assertTrue(http.calls.isEmpty())
        val file = File(File(files, Wire.PICKIN).apply { mkdirs() }, "1.jpg").apply { writeBytes(Images.jpeg(Images.photo(600, 800), 90)) }
        f.post(6, Call.ArtOffer(0, -1, file.name, null, "A"))
        drained()
        assertEquals("a gallery offer passes", 1, (reply(6) as Reply.Offers).offers.size)
    }

    @Test
    fun withFetchNotOfferedACardPhotoAndAKeptPhotoStillShow() {
        fetchOn = false
        val f = features()
        val src = Images.jpeg(Images.photo(40, 60), 90)
        put("A", src, 5)
        inner.artists = PhotoArtists(listOf(PhotoArtist("A", "", 1, null, ""), PhotoArtist("B", "", 2, card(), "")), emptyList())
        val crc = ArtCache.sha256(src).take(8).toLong(16)
        assertEquals("a kept photo shows", PhotoRef("fetch name:a 5", crc, "A", "commons", "Jane Doe", PAGE), ask(f))
        inner.artists = PhotoArtists(listOf(PhotoArtist("A", "", 1, card(), ""), PhotoArtist("B", "", 2, card(), "")), emptyList())
        assertEquals("a card photo shows", CARD, ask(f)?.id)
        val (k, k2) = ArtPicks.keys("G", null, true)
        val pick = ArtPicks.Pick(k, k2, "G", ArtPicks.IMAGE, Sources.GALLERY, "", "gallery:s", "s", null, null, 6)
        photos.art.picks.add(pick)
        photos.art.store(pick, Images.jpeg(Images.photo(400, 600), 90))
        inner.artists = named("G")
        assertTrue("a gallery pick shows", ask(f)?.picked == true)
        drained()
        assertTrue(http.calls.isEmpty())
    }

    @Test
    fun aDifferentListCancelsTheHeldRunAndRunsAfterIt() {
        val f = features()
        val held = http.hold(UTADA_SEARCH)
        inner.artists = named("Utada Hikaru")
        assertNull(ask(f))
        clock.awaitIdle()
        inner.artists = named("Radiohead")
        assertNull(ask(f))
        drained()
        held.release()
        assertEquals(1, runs("Utada Hikaru"))
        assertEquals(1, runs("Radiohead"))
        assertTrue(lines.indexOf("photo fetch cancelled") in 0 until lines.indexOf("${FETCH}Radiohead"))
        assertEquals(1, http.calls.count { "Utada" in it })
        assertTrue(http.calls.contains(RADIOHEAD_SEARCH))
    }

    @Test
    fun aListAskedOfflineRunsWhenTheNetworkComesBack() {
        net = false
        val f = features()
        inner.artists = named("Radiohead")
        assertNull(ask(f))
        drained()
        assertEquals(listOf("photo fetch offline"), fetchLines())
        net = true
        f.online()
        drained()
        assertEquals(1, runs("Radiohead"))
    }

    @Test
    fun aRunThatFailedOnIoRunsAgainAtTheNextAskAndAFinishedOneDoesNot() {
        val f = features()
        inner.artists = named("Radiohead")
        http.answer = { url -> if (url == RADIOHEAD_SEARCH) Response(500, ByteArray(0)) else null }
        assertNull(ask(f))
        drained()
        assertTrue(lines.any { it.startsWith("${FETCH}Radiohead: ") })
        http.answer = { null }
        assertNull(ask(f))
        drained()
        assertTrue(lines.contains("${FETCH}miss Radiohead"))
        assertNull(ask(f))
        f.online()
        drained()
        assertEquals(2, runs("Radiohead"))
    }

    @Test
    fun theKeptPhoneTargetGrowsOnlyPastItself() {
        kept = "720x1280"
        photos.window(W, H)
        assertTrue(targets.isEmpty())
        photos.window(1440, 2560)
        assertEquals(listOf("960x1707"), targets)
    }

    @Test
    fun aFetchedRenderLogsItsSourceAndAFailedOneItsOutcome() {
        val f = features()
        put("A", byteArrayOf(1), 5)
        inner.res = PhotoRes.Ok
        assertNotNull(f.photo(1, "fetch name:a 5", 9, W, H, null))
        assertTrue(lines.contains("photo fetched commons ${W}x$H 0 ms"))
        inner.res = PhotoRes.Stale
        assertNull(f.photo(1, "fetch name:a 5", 9, W, H, null))
        assertTrue(lines.contains("photo fetched stale"))
    }

    @Test
    fun placeholderNamesAreNeverFetched() {
        val f = features()
        inner.artists = named("Unknown Artist", " null ", "Various Artists")
        assertNull(ask(f))
        inner.artists = named("unknown artist", "Radiohead")
        assertNull(ask(f))
        drained()
        assertEquals(listOf("${FETCH}Radiohead", "${FETCH}miss Radiohead"), fetchLines())
    }

    private inner class Stub : Native {
        private var sink: (NativeEvent) -> Unit = {}

        @Volatile
        var artists = PhotoArtists(emptyList(), emptyList())

        @Volatile
        var res = PhotoRes.None

        fun emit(e: NativeEvent) = sink(e)

        override fun listen(sink: (NativeEvent) -> Unit) {
            this.sink = sink
        }

        override fun post(id: Long, call: Call) = sink(NativeEvent.Done(id, Reply.Done))

        override fun duck(on: Boolean) {}

        override fun state(): PlayerState = PlayerState()

        override fun items(): List<Item> = listOf(Item.Generation(1, true))

        override fun query(generation: Long, query: Query): Answer = Answer.Text(null)

        override fun art(generation: Long, ref: ArtRef, maxSide: Int): ArtFile? = null

        override fun photoArtists(generation: Long, track: Long?, text: String?): PhotoArtists = artists

        override fun photoFile(id: String, crc: Long, w: Int, h: Int, signal: CancellationSignal?): PhotoFile =
            PhotoFile(res, false, if (res == PhotoRes.Ok) file(byteArrayOf(1)) else null)

        private fun file(bytes: ByteArray): ArtFile {
            val f = tmp.newFile().apply { writeBytes(bytes) }
            return ArtFile(ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY), 0, bytes.size.toLong())
        }
    }

    private companion object {
        const val FETCH = "photo fetch "
        const val PREFS = "photo"
        const val W = 1080
        const val H = 1920
        const val CARD = "card r0 artist 0000000000000001 700 1700000000 65535 65535"
        const val PAGE = "https://commons.wikimedia.org/wiki/File:A.jpg"
        const val UTADA = "b539e453-c4fe-47e3-8a07-8517eac74429"
        const val UTADA_SEARCH = "https://musicbrainz.org/ws/2/artist/?query=Utada%20Hikaru&fmt=json&limit=10"
        const val QUILL = "00000000-0000-4000-8000-00000000a001"
        const val QUILL_SEARCH = "https://musicbrainz.org/ws/2/artist/?query=Nora%20Quill&fmt=json&limit=10"
        const val ADO_SEARCH = "https://musicbrainz.org/ws/2/artist/?query=Ado&fmt=json&limit=10"
        const val RADIOHEAD_SEARCH = "https://musicbrainz.org/ws/2/artist/?query=Radiohead&fmt=json&limit=10"
    }
}
