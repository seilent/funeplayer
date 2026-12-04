package net.seilent.funeplayer.engine

import android.content.Context
import android.content.SharedPreferences
import android.os.CancellationSignal
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.api.ScrobbleView
import net.seilent.funekit.artist.ArtBlocks
import net.seilent.funekit.artist.ArtCache
import net.seilent.funekit.artist.ArtExtension
import net.seilent.funekit.artist.ArtPicks
import net.seilent.funekit.artist.ArtistArt
import net.seilent.funekit.artist.AwtCodec
import net.seilent.funekit.artist.BrowseFeed
import net.seilent.funekit.artist.Credit
import net.seilent.funekit.artist.Fixtures
import net.seilent.funekit.artist.HttpRun
import net.seilent.funekit.artist.Images
import net.seilent.funekit.artist.PickLink
import net.seilent.funekit.artist.Response
import net.seilent.funekit.artist.Sources
import net.seilent.funekit.artist.TEST_AGENT
import net.seilent.funekit.artist.VirtualClock
import net.seilent.funekit.artist.Wikimedia
import net.seilent.funeplayer.artist.PlayerHost
import net.seilent.funeplayer.wire.Answer
import net.seilent.funeplayer.wire.ArtRow
import net.seilent.funeplayer.wire.ArtSource
import net.seilent.funeplayer.wire.Call
import net.seilent.funeplayer.wire.Item
import net.seilent.funeplayer.wire.PhotoRef
import net.seilent.funeplayer.wire.PickWindow
import net.seilent.funeplayer.wire.Query
import net.seilent.funeplayer.wire.Reply
import net.seilent.funeplayer.wire.Wire
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.imageio.ImageIO

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PhotoStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val clock = VirtualClock()
    private val http = Fixtures(ClassLoader.getSystemClassLoader()).also {
        it.clock = clock
        it.now = { clock.now() }
    }
    private val pool = clock.executor(1)
    private val acts = clock.executor(1)
    private val browse = clock.executor(ArtistArt.BROWSE_WORKERS + 1)
    private val inner = Stub()
    private val seen = CopyOnWriteArrayList<NativeEvent>()
    private val lines = CopyOnWriteArrayList<String>()
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences(PREFS, Context.MODE_PRIVATE).also { on(it, Wikimedia.SOURCE) }
    private val files by lazy { tmp.newFolder("files") }

    @Volatile
    private var space = 1L shl 30

    @Volatile
    private var unmetered = true

    private val photos by lazy { photos() }

    private fun photos(act: ExecutorService = acts, ext: List<ArtExtension> = emptyList()) = Photos(
        http, AwtCodec(), files, { TEST_AGENT }, prefs, clock, { clock.now() }, { true }, { unmetered }, pool, act, { null }, {},
        { lines += it }, { space }, browses = browse, extensions = ext,
    )

    @After
    fun stop() {
        pool.shutdownNow()
        acts.shutdownNow()
        browse.shutdownNow()
    }

    private fun stopped(): ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor().also { it.shutdown() }

    private fun features(p: Photos = photos): Features = Features(
        inner, { _, _ -> Plays(0, false, emptyList()) }, { throw IOException("no scrobbles") }, { ScrobbleView() }, { _, _ -> true },
        { false }, { false }, {}, { PlayerLyrics.Found.Miss }, LyricBreakers(), { PlayerLyrics.Found.Miss }, stopped(), stopped(), { 0L }, { 0L }, log = { lines += it }, photos = p,
    ).also { it.listen { e -> seen += e } }

    private fun ask(f: Features): PhotoRef? = (f.query(1, Query.Photo(7)) as Answer.Photo).ref

    private fun named(vararg names: String) = PhotoArtists(names.mapIndexed { i, n -> PhotoArtist(n, "", i + 1L, null, "") }, emptyList())

    private fun on(p: SharedPreferences, vararg ids: String) {
        val e = p.edit()
        for (id in PlayerHost.ORDER) e.putBoolean(id, id in ids)
        e.commit()
    }

    private fun reply(id: Long): Reply = seen.filterIsInstance<NativeEvent.Done>().last { it.id == id }.reply

    private fun runs(name: String) = lines.count { it == "photo fetch $name" }

    private fun put(name: String, source: ByteArray, at: Long) = photos.art.cache.putHit(
        ArtCache.Entry("name:${name.lowercase()}", name, null, Wikimedia.SOURCE, Credit("Jane Doe", "CC BY 4.0", PAGE), "https://upload.wikimedia.org/a.jpg", at),
        source,
    )

    private fun shown(f: Features, vararg names: String): PhotoRef {
        inner.artists = named(*names)
        assertNull(ask(f))
        drained()
        return checkNotNull(ask(f))
    }

    private fun drained() {
        assertEquals(0, clock.drained())
        clock.check()
    }

    private fun staged(n: Int, jpeg: ByteArray): File = File(File(files, Wire.PICKIN).apply { mkdirs() }, "$n.jpg").apply { writeBytes(jpeg) }

    private fun halves(w: Int, h: Int): ByteArray {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = Color.WHITE
        g.fillRect(w / 2, 0, w - w / 2, h)
        g.dispose()
        return Images.jpeg(img, 92)
    }

    private fun luma(jpeg: ByteArray, x: Int, y: Int): Int {
        val rgb = ImageIO.read(ByteArrayInputStream(jpeg)).getRGB(x, y)
        return ((rgb shr 16 and 0xff) + (rgb shr 8 and 0xff) + (rgb and 0xff)) / 3
    }

    @Test
    fun aBlockAPickAndItsCropOutliveANewPhotosOnTheDir() {
        val block = ArtBlocks.Block("name:a", null, Wikimedia.SOURCE, "File:A.jpg", "s1", "A", 5)
        val pick = ArtPicks.Pick("name:a", null, "A", ArtPicks.IMAGE, Wikimedia.SOURCE, "https://upload.wikimedia.org/a.jpg", "File:A.jpg", "s2", null, null, 6)
        photos.art.blocks.add(block)
        photos.art.blocks.save()
        photos.art.picks.add(pick)
        photos.art.picks.setPoint(pick, 400 to 300)
        photos.art.picks.save()
        val again = photos()
        assertEquals("a new photos reads the block back", listOf<ArtBlocks.Record>(block), again.art.blocks.records())
        assertEquals(listOf(pick), again.art.picks.list())
        assertEquals(400 to 300, again.art.picks.point(pick))
    }

    @Test
    fun theBareScanRunsAgainAfterANullScan() {
        on(prefs)
        val f = features()
        inner.artists = named("Ado")
        assertNull(ask(f))
        drained()
        assertTrue(lines.contains("photo bare scan skipped"))
        assertFalse("a null scan sets nothing", prefs.getBoolean(Photos.BARE_SCAN, false))
        on(prefs, Wikimedia.SOURCE)
        inner.artists = named("Radiohead")
        assertNull(ask(f))
        drained()
        assertTrue(lines.contains("photo bare scan dropped 0"))
        assertTrue(prefs.getBoolean(Photos.BARE_SCAN, false))
    }

    @Test
    fun storageUnderTheSourceCapAsksNothingAndLeavesTheListUnfinished() {
        space = 1L shl 20
        val f = features()
        inner.artists = named("Utada Hikaru")
        assertNull(ask(f))
        drained()
        assertTrue("storage low asks nothing", http.calls.isEmpty())
        assertTrue(lines.contains("photo fetch Utada Hikaru: storage low"))
        space = 1L shl 30
        f.online()
        drained()
        assertTrue(lines.contains("photo fetched Utada Hikaru commons"))
    }

    @Test
    fun aRefWhoseAtMovedRecordsNothing() {
        val f = features()
        put("A", byteArrayOf(1), 5)
        inner.artists = named("A")
        val ref = checkNotNull(ask(f))
        put("A", byteArrayOf(2), 6)
        f.post(3, Call.ArtBlock(ref.id, ref.crc, false))
        drained()
        assertTrue("a moved photo records no block", photos.art.blocks.records().isEmpty())
        assertEquals(Reply.Text("photo changed"), reply(3))
    }

    @Test
    fun theBlockedArtistIsFetchedAgain() {
        val f = features()
        val first = shown(f, "Utada Hikaru")
        f.post(3, Call.ArtBlock(first.id, first.crc, false))
        drained()
        assertEquals(Reply.Text("image blocked"), reply(3))
        assertTrue(seen.any { ((it as? NativeEvent.Change)?.item as? Item.ArtState)?.view?.let { v -> v.blocked == 1 && v.revision == 1L } == true })
        assertNull(ask(f))
        drained()
        assertEquals("the block asks the artist again", 2, runs("Utada Hikaru"))
        val next = checkNotNull(ask(f))
        assertNotEquals(first.page, next.page)
    }

    @Test
    fun aTaggedArtistOrNoOfferGivesNoWrongArtist() {
        val f = features()
        assertTrue("a name found by search offers wrong artist", shown(f, "Utada Hikaru").wrong)
        inner.artists = PhotoArtists(listOf(PhotoArtist("Utada Hikaru", UTADA, 1, null, "")), emptyList())
        assertFalse("a tagged artist takes no wrong artist", checkNotNull(ask(f)).wrong)
        put("A", byteArrayOf(1), 5)
        inner.artists = named("A")
        val plain = checkNotNull(ask(f))
        assertFalse(plain.wrong)
        f.post(3, Call.ArtBlock(plain.id, plain.crc, true))
        drained()
        assertEquals(Reply.Text("wrong artist not offered"), reply(3))
        assertTrue(photos.art.blocks.records().isEmpty())
    }

    @Test
    fun wrongArtistResolvesAnotherMbid() {
        val f = features()
        val first = shown(f, "Utada Hikaru")
        f.post(3, Call.ArtBlock(first.id, first.crc, true))
        drained()
        assertEquals(Reply.Text("marked wrong artist"), reply(3))
        assertNull(ask(f))
        drained()
        assertNotEquals("the rejected mbid is not looked up again", UTADA, photos.art.cache.mbid("Utada Hikaru")?.mbid)
        assertEquals(2, http.calls.count { it == UTADA_SEARCH })
    }

    @Test
    fun anUnblockedWrongArtistResolvesItsNameAgain() {
        val f = features()
        val first = shown(f, "Utada Hikaru")
        f.post(3, Call.ArtBlock(first.id, first.crc, true))
        drained()
        assertNull(ask(f))
        drained()
        val row = (f.query(1, Query.ArtLists) as Answer.ArtLists).blocked.single()
        assertEquals(ArtRow("Utada Hikaru", "wrong artist", UTADA, row.at, ArtRow.REJECT), row)
        f.post(4, Call.ArtUnblock(row.key, row.at, true))
        drained()
        assertEquals(Reply.Done, reply(4))
        assertTrue(photos.art.blocks.records().isEmpty())
        assertNull(ask(f))
        drained()
        assertEquals("the unblocked name is searched again", 3, http.calls.count { it == UTADA_SEARCH })
        assertTrue(checkNotNull(ask(f)).id.startsWith("${Photos.FETCHED}$UTADA "))
    }

    @Test
    fun anUnwritableBlocksFileLogsAndHoldsTheBlock() {
        val f = features()
        put("A", byteArrayOf(1), 5)
        inner.artists = named("A")
        val ref = checkNotNull(ask(f))
        File(files, "artblock.tsv.tmp").mkdirs()
        f.post(3, Call.ArtBlock(ref.id, ref.crc, false))
        drained()
        assertEquals(Reply.Text("image blocked"), reply(3))
        assertTrue(lines.contains("photo blocks not saved: write artblock.tsv.tmp"))
        assertEquals(1, photos.art.blocks.records().size)
        assertNull(photos.ref("A", null))
    }

    @Test
    fun aBlockedPhotoLandingAgainWhileAFetchRunsStaysUnshown() {
        val f = features()
        val first = shown(f, "Utada Hikaru")
        val e = checkNotNull(photos.art.cache.hit(UTADA))
        val src = checkNotNull(photos.art.cache.source(UTADA))
        f.post(3, Call.ArtBlock(first.id, first.crc, false))
        drained()
        val held = http.hold(MB_UTADA)
        assertNull(ask(f))
        clock.awaitIdle()
        photos.art.cache.putHit(ArtCache.Entry(e.key, e.name, e.mbid, e.source, e.credit, e.url, e.at + 1, e.id, e.sha, e.resolvedBy), src)
        assertNull("the blocked photo landing again shows nothing", ask(f))
        held.release()
        drained()
        val next = checkNotNull(ask(f))
        assertNotEquals(first.page, next.page)
        assertNotNull(photos.art.cache.hit(UTADA))
    }

    @Test
    fun aMovedOrderOutlivesARestartAndLeadsTheFetch() {
        on(prefs, Wikimedia.SOURCE, Sources.DEEZER)
        val f = features()
        f.post(3, Call.ArtSources(listOf(Sources.DEEZER, Wikimedia.SOURCE), listOf(Wikimedia.SOURCE, Sources.DEEZER)))
        drained()
        assertEquals(Reply.Done, reply(3))
        assertEquals("the order outlives a restart", listOf(Sources.DEEZER, Wikimedia.SOURCE), photos().sources().ordered)
        shown(f, "Utada Hikaru")
        val deezer = http.calls.indexOfFirst { "api.deezer.com" in it }
        assertTrue("deezer is asked before commons", deezer in 0 until http.calls.indexOfFirst { "commons.wikimedia.org" in it })
    }

    @Test
    fun fanartTvTurnsOnWithItsKeyAndLeadsTheFetchInTheStoredOrder() {
        val f = features()
        f.post(3, Call.ArtSources(PlayerHost.ORDER, PlayerHost.ORDER))
        drained()
        assertFalse("fanart.tv with no key is not enabled", Sources.FANART_TV in photos.sources().enabled)
        assertEquals(ArtSource(Sources.FANART_TV, "fanart.tv", true, false), photos.state().view.sources.first())
        f.post(4, Call.ArtKey("k"))
        drained()
        assertEquals("fanart.tv with its key is enabled", PlayerHost.ORDER.toSet(), photos.sources().enabled)
        inner.artists = PhotoArtists(listOf(PhotoArtist("Utada Hikaru", UTADA, 1, null, "")), emptyList())
        assertNull(ask(f))
        drained()
        val fanart = http.calls.indexOf(FANART_UTADA)
        assertTrue("fanart.tv is asked: ${http.calls}", fanart >= 0)
        assertTrue("fanart.tv is asked first in the stored order", http.calls.take(fanart).none { "commons.wikimedia.org" in it || "api.deezer.com" in it })
    }

    @Test
    fun aStoredTheAudioDbOrDiscogsReadsAsNothing() {
        prefs.edit().putBoolean(Sources.THE_AUDIO_DB, true).putBoolean(Sources.DISCOGS, true).putString(ORDER_KEY, "theaudiodb,discogs,deezer,commons").commit()
        val old = setOf(Sources.THE_AUDIO_DB, Sources.DISCOGS)
        assertTrue("a stored theaudiodb or discogs is in no order", photos.sources().order.none { it in old })
        assertEquals(setOf(Wikimedia.SOURCE), photos.sources().enabled)
        assertEquals(listOf(Sources.DEEZER, Wikimedia.SOURCE, Sources.FANART_TV), photos.state().view.sources.map { it.id })
        val f = features()
        f.post(3, Call.ArtSources(listOf(Wikimedia.SOURCE, Sources.DEEZER), listOf(Wikimedia.SOURCE)))
        drained()
        assertEquals(Reply.Done, reply(3))
        assertEquals("commons,deezer,fanarttv", prefs.getString(ORDER_KEY, null))
    }

    @Test
    fun clearingDeezerKeepsTheCommonsPhotoAndADeezerPick() {
        val f = features()
        val pick = "${ArtPicks.PREFIX}name:c"
        put("A", byteArrayOf(1), 5)
        photos.art.cache.putHit(ArtCache.Entry("name:b", "B", null, Sources.DEEZER, null, "https://cdn-images.dzcdn.net/b.jpg", 6), byteArrayOf(2))
        photos.art.cache.putHit(ArtCache.Entry(pick, "C", null, Sources.DEEZER, null, "https://cdn-images.dzcdn.net/c.jpg", 7), byteArrayOf(3))
        f.post(3, Call.ArtClear(Sources.DEEZER))
        drained()
        assertNotNull("clearing deezer keeps the commons photo", photos.art.cache.hit("name:a"))
        assertEquals(Reply.Number(1), reply(3))
        assertNull(photos.art.cache.hit("name:b"))
        assertNotNull(photos.art.cache.hit(pick))
        f.post(4, Call.ArtClear(null))
        drained()
        assertEquals(Reply.Number(1), reply(4))
        assertNull(photos.art.cache.hit("name:a"))
        assertNotNull("both clears keep picks", photos.art.cache.hit(pick))
    }

    @Test
    fun aGrownTargetUpgradesOnUnmeteredOnly() {
        val f = features()
        put("A", Images.jpeg(Images.photo(200, 300), 90), 5)
        inner.artists = named("A")
        unmetered = false
        photos.window(1080, 1920)
        assertNotNull(ask(f))
        drained()
        assertEquals("a metered run upgrades nothing", "", photos.art.cache.hit("name:a")?.sized)
        unmetered = true
        photos.window(1440, 2560)
        assertNotNull(ask(f))
        drained()
        assertTrue(lines.contains("photo upgrade A"))
        assertTrue(photos.art.cache.hit("name:a")?.sized.orEmpty().isNotEmpty())
    }

    @Test
    fun theArtistOnScreenUpgradesWhenTheNetworkTurnsUnmetered() {
        val f = features()
        put("A", Images.jpeg(Images.photo(200, 300), 90), 5)
        inner.artists = named("A")
        unmetered = false
        photos.window(1080, 1920)
        assertNotNull(ask(f))
        drained()
        assertEquals("", photos.art.cache.hit("name:a")?.sized)
        unmetered = true
        photos.onUnmetered()
        drained()
        assertTrue("the artist on screen upgrades once the network is unmetered", photos.art.cache.hit("name:a")?.sized.orEmpty().isNotEmpty())
        assertTrue(lines.contains("photo upgrade A"))
    }

    @Test
    fun aPickRendersAtItsCropPoint() {
        val f = features()
        staged(1, halves(1000, 500))
        f.post(3, Call.ArtOffer(0, -1, "1.jpg", null, "A"))
        drained()
        val offers = reply(3) as Reply.Offers
        assertEquals(PickWindow(312, 0, 375, 500), offers.offers.single().window)
        f.post(4, Call.ArtPick(offers.id, 0, PickWindow(625, 0, 375, 500), "A", null, true))
        drained()
        assertEquals(Reply.Done, reply(4))
        assertEquals(812 to 333, photos.art.picks.point(photos.art.picks.list().single()))
        inner.artists = named("A")
        val ref = checkNotNull(ask(f))
        assertTrue(ref.picked)
        val shot = photos.render(ref.id, 360, 480) { false }
        assertEquals(PhotoRes.Ok, shot.res)
        assertTrue("a pick renders at its crop point", luma(shot.bytes, 4, 240) > 200)
    }

    @Test
    fun aPickShowsOverTheCardPhotoAndNoneShowsNone() {
        val f = features()
        inner.artists = PhotoArtists(listOf(PhotoArtist("A", "", 1, CARD, "")), emptyList())
        assertTrue(checkNotNull(ask(f)).card)
        val (k, k2) = ArtPicks.keys("A", null, true)
        val pick = ArtPicks.Pick(k, k2, "A", ArtPicks.IMAGE, Sources.GALLERY, "", "gallery:s", "s", null, null, 6)
        photos.art.picks.add(pick)
        photos.art.store(pick, Images.jpeg(Images.photo(400, 600), 90))
        val ref = checkNotNull(ask(f))
        assertFalse("a pick shows over the card photo", ref.card)
        assertTrue(ref.picked)
        photos.art.picks.add(pick.copy(kind = ArtPicks.NONE, at = 7))
        assertNull("a none pick shows none, the card included", ask(f))
        drained()
    }

    @Test
    fun aGalleryOfferDeletesItsStagingFile() {
        val f = features()
        val file = staged(1, Images.jpeg(Images.photo(600, 800), 90))
        f.post(3, Call.ArtOffer(0, -1, file.name, null, "A"))
        drained()
        assertFalse("the staging file goes", file.exists())
        assertEquals(ArtPicks.IMAGE, (reply(3) as Reply.Offers).offers.single().kind)
        val outside = File(files, "a.jpg").apply { writeBytes(Images.jpeg(Images.photo(600, 800), 90)) }
        f.post(4, Call.ArtOffer(0, -1, "../a.jpg", null, "A"))
        drained()
        assertTrue("a name outside the staging form reads nothing", outside.exists())
        assertEquals(PickLink.NOT_IMAGE, (reply(4) as Reply.Offers).refused)
    }

    @Test
    fun anUndonePickFetchesAgain() {
        val f = features()
        val (k, k2) = ArtPicks.keys("Utada Hikaru", null, true)
        photos.art.picks.add(ArtPicks.Pick(k, k2, "Utada Hikaru", ArtPicks.NONE, "", "", "", "", null, null, 6))
        inner.artists = named("Utada Hikaru")
        assertNull(ask(f))
        drained()
        assertNull(ask(f))
        drained()
        assertEquals(1, runs("Utada Hikaru"))
        val row = (f.query(1, Query.ArtLists) as Answer.ArtLists).picked.single()
        f.post(3, Call.ArtUndoPick(row.key, row.at))
        drained()
        assertEquals(Reply.Done, reply(3))
        assertNull(ask(f))
        drained()
        assertEquals("an undone pick fetches again", 2, runs("Utada Hikaru"))
        assertNotNull(ask(f))
    }

    @Test
    fun aStoppedBrowseFetchesNothingMore() {
        on(prefs, Sources.DEEZER)
        val f = features()
        val held = http.hold(TSUKI_DEEZER)
        f.post(3, Call.ArtBrowse("TSUKI", null, 53, ""))
        clock.awaitIdle()
        val id = (reply(3) as Reply.Id).value
        f.post(4, Call.ArtStop(id))
        clock.awaitIdle()
        held.release()
        drained()
        assertEquals(Reply.Done, reply(4))
        assertTrue("a stopped browse fetches nothing more", http.calls.none { "dzcdn.net" in it })
        assertEquals(Answer.Browse(emptyList(), emptyList(), true), f.query(1, Query.Browse(id, 0)))
    }

    @Test
    fun aStoppedOfferRepliesClosed() {
        val f = features()
        val held = http.hold(LINK)
        f.post(3, Call.ArtOffer(0, -1, null, LINK, "A"))
        clock.awaitIdle()
        f.post(4, Call.ArtStop(Call.ArtStop.OFFER))
        clock.awaitIdle()
        held.release()
        drained()
        assertEquals(Reply.Done, reply(4))
        val r = seen.filterIsInstance<NativeEvent.Done>().lastOrNull { it.id == 3L }?.reply as? Reply.Offers
        assertNotNull("a stopped offer replies closed", r)
        assertEquals(Reply.Offers(checkNotNull(r).id, emptyList()), r)
    }

    @Test
    fun aBlockedPickTurnsNoneAndItsUnblockBringsItBack() {
        val f = features()
        staged(1, halves(1000, 500))
        f.post(3, Call.ArtOffer(0, -1, "1.jpg", null, "A"))
        drained()
        f.post(4, Call.ArtPick((reply(3) as Reply.Offers).id, 0, null, "A", null, true))
        drained()
        inner.artists = named("A")
        val ref = checkNotNull(ask(f))
        assertTrue(ref.picked)
        f.post(5, Call.ArtBlock(ref.id, ref.crc, false))
        drained()
        assertEquals(Reply.Text("image blocked"), reply(5))
        assertEquals("a blocked pick turns none", ArtPicks.NONE, photos.art.picks.of(null, "A")?.kind)
        assertNull(ask(f))
        drained()
        val row = (f.query(1, Query.ArtLists) as Answer.ArtLists).blocked.single()
        f.post(6, Call.ArtUnblock(row.key, row.at, false))
        drained()
        assertEquals("the unblock gives the pick back", ArtPicks.IMAGE, photos.art.picks.of(null, "A")?.kind)
        assertTrue(photos.art.blocks.records().isEmpty())
        assertNull(ask(f))
        drained()
        assertTrue(checkNotNull(ask(f)).picked)
    }

    @Test
    fun aPastedMusicBrainzLinkPicksThatArtist() {
        val f = features()
        f.post(3, Call.ArtOffer(0, -1, null, "https://musicbrainz.org/artist/$UTADA", "Utada Hikaru"))
        drained()
        val offers = reply(3) as Reply.Offers
        assertEquals(listOf(ArtPicks.ARTIST), offers.offers.map { it.kind })
        f.post(4, Call.ArtPick(offers.id, 0, null, "Utada Hikaru", null, true))
        drained()
        assertEquals(Reply.Done, reply(4))
        val p = checkNotNull(photos.art.picks.of(null, "Utada Hikaru"))
        assertEquals("a pasted musicbrainz link picks that artist", UTADA, p.mbid)
        assertEquals(ArtPicks.ARTIST, p.kind)
    }

    @Test
    fun aPickWhoseOldEntryWillNotGoIsStillKept() {
        val f = features()
        val (k, k2) = ArtPicks.keys("A", null, true)
        val old = ArtPicks.Pick(k, k2, "A", ArtPicks.IMAGE, Sources.GALLERY, "", "gallery:o", "o", null, null, 5)
        photos.art.picks.add(old)
        photos.art.store(old, Images.jpeg(Images.photo(400, 600), 90))
        val src = checkNotNull(File(files, "art").listFiles { it.name.endsWith(".src") }?.single())
        assertTrue(src.delete())
        File(src, "held").apply { parentFile?.mkdirs() }.writeBytes(byteArrayOf(1))
        staged(1, halves(1000, 500))
        f.post(3, Call.ArtOffer(0, -1, "1.jpg", null, "A"))
        drained()
        f.post(4, Call.ArtPick((reply(3) as Reply.Offers).id, 0, null, "A", null, true))
        drained()
        assertNotEquals("a pick whose old entry will not go is still kept", old.id, photos.art.picks.of(null, "A")?.id)
        assertTrue(lines.any { it.startsWith("photo forget not saved") })
    }

    @Test
    fun aStopQueuedBeforeAnOfferLeavesTheOffer() {
        val queued = Queued()
        val f = features(photos(queued))
        http.answer = { u -> if (u == LINK) Response(200, Images.jpeg(Images.photo(600, 800), 90)) else null }
        val held = http.hold(LINK)
        f.post(3, Call.ArtStop(Call.ArtStop.OFFER))
        f.post(4, Call.ArtOffer(0, -1, null, LINK, "A"))
        queued.runAll()
        clock.awaitIdle()
        held.release()
        drained()
        assertEquals("a stop queued before an offer leaves the offer", 1, (reply(4) as Reply.Offers).offers.size)
    }

    @Test
    fun aPickWhoseGalleryCopyWillNotSaveStillShows() {
        val f = features()
        File(files, "pickimg").writeBytes(byteArrayOf(1))
        staged(1, halves(1000, 500))
        f.post(3, Call.ArtOffer(0, -1, "1.jpg", null, "A"))
        drained()
        f.post(4, Call.ArtPick((reply(3) as Reply.Offers).id, 0, null, "A", null, true))
        drained()
        inner.artists = named("A")
        assertTrue("a pick whose gallery copy will not save still shows", checkNotNull(ask(f)).picked)
        assertTrue(lines.any { it.startsWith("photo gallery not saved") })
    }

    @Test
    fun aKeyInALoggedUrlIsRedacted() {
        val f = features()
        val keyed = "$LINK?api_key=$KEY"
        http.answer = { u -> if (u == keyed) throw IllegalStateException("no answer for $u") else null }
        f.post(3, Call.ArtOffer(0, -1, null, keyed, "A"))
        drained()
        assertEquals(PickLink.UNREACHABLE, (reply(3) as Reply.Offers).refused)
        assertTrue("a key in a logged url is redacted", lines.none { KEY in it })
        assertTrue(lines.toString(), lines.any { it.startsWith("photo offer: ") && "api_key=x" in it })
    }

    @Test
    fun aPhotosWithNoExtensionHasNoYouTubeId() {
        assertFalse("a photos with no extension has no youtube row", photos.state().view.sources.any { it.id == YOUTUBE })
        assertFalse(YOUTUBE in photos.sources().order)
        assertFalse(YOUTUBE in photos.sources().enabled)
    }

    @Test
    fun anExtensionSourceSitsAfterFanartTvOnByDefaultWithARow() {
        val p = photos(ext = listOf(StubExt(STUB)))
        assertEquals(listOf(Sources.FANART_TV, STUB, Wikimedia.SOURCE, Sources.DEEZER), p.sources().order)
        assertEquals("an extension source is on by default in plugins", mapOf(STUB to true), p.sources().plugins)
        assertTrue(STUB in p.sources().enabled)
        assertEquals(ArtSource(STUB, STUB, true), p.state().view.sources[1])
    }

    @Test
    fun aStoredOrderFromBeforeTheExtensionTakesItAfterFanartTv() {
        prefs.edit().putString(ORDER_KEY, "deezer,fanarttv,commons").commit()
        assertEquals(
            "a stored order takes the extension after fanart.tv",
            listOf(Sources.DEEZER, Sources.FANART_TV, STUB, Wikimedia.SOURCE),
            photos(ext = listOf(StubExt(STUB))).sources().order,
        )
        prefs.edit().putString(ORDER_KEY, "deezer,commons").commit()
        assertEquals(listOf(Sources.DEEZER, Wikimedia.SOURCE, Sources.FANART_TV, STUB), photos(ext = listOf(StubExt(STUB))).sources().order)
    }

    @Test
    fun anExtensionsTwoSectionsListItsLabelOnceWithTheFirstSectionsTilesFirst() {
        on(prefs)
        http.answer = { u -> if (u.startsWith(STUB_IMG)) Response(200, Images.jpeg(Images.photo(40, 40), 90)) else null }
        val gate = clock.condition()
        val later = AtomicBoolean()
        val early = AtomicBoolean()
        val ext = StubExt(STUB, listOf(STUB, STUB_MORE)) { section, b ->
            if (section == STUB) {
                gate.await(HttpRun.current(), clock.now() + GATE_MS) { later.get() }
                early.set(later.get())
                b.tile(STUB, FIRST, "$STUB_IMG/first", "$STUB_IMG/first-full", FIRST)
            } else {
                b.tile(STUB, LATER, "$STUB_IMG/later", "$STUB_IMG/later-full", LATER)
                later.set(true)
                gate.signalAll()
            }
        }
        val f = features(photos(ext = listOf(ext)))
        f.post(3, Call.ArtBrowse("A", null, 53, ""))
        drained()
        val a = f.query(1, Query.Browse((reply(3) as Reply.Id).value, 0)) as Answer.Browse
        assertTrue("premise: the later section's tile lands before the first section's", early.get())
        assertEquals("an extension's label shows once", 1, a.sections.count { it == STUB })
        assertEquals("both sections' tiles carry the extension's label", listOf(STUB, STUB), a.tiles.map { it.section })
        assertEquals("the first section's tiles list first", listOf(FIRST, LATER), a.tiles.map { it.caption })
    }

    @Test
    fun anUnavailableSearchGivesItsLabelsLine() {
        on(prefs)
        val ext = StubExt(STUB, listOf(STUB, STUB_MORE)) { section, b -> if (section == STUB_MORE) b.search(BrowseFeed.Search.Unavailable()) }
        val f = features(photos(ext = listOf(ext)))
        f.post(3, Call.ArtBrowse("A", null, 53, ""))
        drained()
        val a = f.query(1, Query.Browse((reply(3) as Reply.Id).value, 0)) as Answer.Browse
        assertEquals("an unavailable search gives its line", mapOf(STUB to "$STUB search unavailable"), a.lines)
    }

    @Test
    fun anExtensionTurnedOffAndMovedUpOutlivesANewPhotos() {
        val ext = listOf(StubExt(STUB))
        val f = features(photos(ext = ext))
        f.post(3, Call.ArtSources(listOf(STUB, Sources.FANART_TV, Wikimedia.SOURCE, Sources.DEEZER), listOf(Wikimedia.SOURCE)))
        drained()
        assertEquals(Reply.Done, reply(3))
        val again = photos(ext = ext)
        assertFalse("an extension turned off reads off", again.state().view.sources.first { it.id == STUB }.on)
        assertEquals("an extension moved up keeps its place", STUB, again.sources().order.first())
        assertFalse(STUB in again.sources().enabled)
    }

    private class StubExt(
        override val source: String,
        override val sections: List<String> = listOf(source),
        private val body: (String, ArtExtension.Browse) -> Unit = { _, _ -> },
    ) : ArtExtension {
        override fun browse(section: String, b: ArtExtension.Browse) = body(section, b)
    }

    private class Queued : AbstractExecutorService() {
        private val tasks = ArrayDeque<Runnable>()

        override fun execute(command: Runnable) {
            synchronized(tasks) { tasks.addLast(command) }
        }

        fun runAll() {
            while (true) (synchronized(tasks) { tasks.removeFirstOrNull() } ?: return).run()
        }

        override fun shutdown() {}

        override fun shutdownNow(): MutableList<Runnable> = ArrayList()

        override fun isShutdown() = false

        override fun isTerminated() = false

        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    }

    private inner class Stub : Native {
        private var sink: (NativeEvent) -> Unit = {}

        @Volatile
        var artists = PhotoArtists(emptyList(), emptyList())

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

        override fun photoFile(id: String, crc: Long, w: Int, h: Int, signal: CancellationSignal?): PhotoFile = PhotoFile(PhotoRes.None, false, null)
    }

    private companion object {
        const val PREFS = "photo"
        const val ORDER_KEY = "order"
        const val PAGE = "https://commons.wikimedia.org/wiki/File:A.jpg"
        const val UTADA = "b539e453-c4fe-47e3-8a07-8517eac74429"
        const val UTADA_SEARCH = "https://musicbrainz.org/ws/2/artist/?query=Utada%20Hikaru&fmt=json&limit=10"
        const val MB_UTADA = "https://musicbrainz.org/ws/2/artist/b539e453-c4fe-47e3-8a07-8517eac74429?inc=url-rels&fmt=json"
        const val FANART_UTADA = "https://webservice.fanart.tv/v3/music/b539e453-c4fe-47e3-8a07-8517eac74429?api_key=k"
        const val TSUKI_DEEZER = "https://api.deezer.com/search/artist?q=TSUKI"
        const val LINK = "https://example.org/a.jpg"
        const val KEY = "redactme"
        const val YOUTUBE = "youtube"
        const val STUB = "stub"
        const val STUB_MORE = "stub more"
        const val STUB_IMG = "https://example.org/stub"
        const val FIRST = "first"
        const val LATER = "later"
        const val GATE_MS = 10_000L
        val CARD = CardPhoto(1, CardTier.Artist, 700, 1_700_000_000, 3, 420, 310, "A", "commons", "Jane Doe")
    }
}
