package net.seilent.funeplayer.engine

import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.api.ScrobbleView
import net.seilent.funekit.api.engine.Root
import net.seilent.funeplayer.wire.Answer
import net.seilent.funeplayer.wire.Call
import net.seilent.funeplayer.wire.Item
import net.seilent.funeplayer.wire.PhotoRef
import net.seilent.funeplayer.wire.Query
import net.seilent.funeplayer.wire.Reply
import net.seilent.funeplayer.wire.Wire
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PhotosTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val inner = Stub()
    private val seen = CopyOnWriteArrayList<NativeEvent>()
    private val lines = CopyOnWriteArrayList<String>()
    private val kept = CopyOnWriteArrayList<Boolean>()

    private fun stopped(): ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor().also { it.shutdown() }

    private fun features(on: Boolean = true): Features = Features(
        inner, { _, _ -> Plays(0, false, emptyList()) }, { throw IOException("no scrobbles") }, { ScrobbleView() }, { _, _ -> true },
        { false }, { false }, {}, { PlayerLyrics.Found.Miss }, LyricBreakers(), { PlayerLyrics.Found.Miss }, stopped(), stopped(), { 0L }, { 0L }, log = { lines += it },
        photoAtStart = { on }, keepPhoto = { kept += it },
    ).also { it.listen { e -> seen += e } }

    private fun file(bytes: ByteArray): ArtFile {
        val f = tmp.newFile().apply { writeBytes(bytes) }
        return ArtFile(ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY), 0, bytes.size.toLong())
    }

    private fun card(root: Long, tier: CardTier, crc: Long) = CardPhoto(root, tier, 700, 1_700_000_000, crc, 420, 310, "B", "commons", "Jane Doe")

    private fun parked(t: Thread): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S)
        while (System.nanoTime() < end) if (t.state == Thread.State.TIMED_WAITING) return true
        return false
    }

    private fun photoStates(): List<Item.PhotoState> = seen.mapNotNull { (it as? NativeEvent.Change)?.item as? Item.PhotoState }

    @Test
    fun theFirstArtistWithACardPhotoAnswersItsRef() {
        val f = features()
        inner.artists = PhotoArtists(
            listOf(PhotoArtist("A", "", 1, null, "no sidecar"), PhotoArtist("B", "", 0x0123456789abcdefL, card(2, CardTier.Source, 0x5EC5), "")),
            listOf(PhotoStore(2, "found")),
        )
        val ref = (f.query(4, Query.Photo(7)) as Answer.Photo).ref
        assertEquals(PhotoRef("card r2 source 0123456789abcdef 700 1700000000 420 310", 0x5EC5, "B", "commons", "Jane Doe", "", card = true), ref)
        assertEquals(listOf(7L to null), inner.asked)
        assertTrue(lines.contains("photo store r2: found"))
        assertTrue(lines.contains("photo card 0000000000000001 source skipped: no sidecar"))
        assertEquals(Answer.Photo(ref), f.query(4, Query.PhotoOf("A; B")))
        assertEquals(7L to null, inner.asked[0])
        assertEquals(null to "A; B", inner.asked[1])
        inner.artists = PhotoArtists(listOf(PhotoArtist("A", "", 1, null, "")), emptyList())
        assertEquals(Answer.Photo(null), f.query(4, Query.Photo(7)))
        assertTrue(lines.contains("photo none 1 artists"))
    }

    @Test
    fun aKeptPhotoIsServedWithNoLaneAndNoRender() {
        val f = features()
        inner.hold = CountDownLatch(1)
        val holder = thread { f.photo(1, ID, 0, W, H, null) }
        assertTrue(inner.entered.await(WAIT_S, TimeUnit.SECONDS))
        val file = file(byteArrayOf(1, 2, 3))
        inner.kept = file
        assertSame(file, f.photo(1, ID2, 0, W, H, null))
        assertEquals(listOf(ID), inner.renders)
        inner.hold?.countDown()
        holder.join()
    }

    @Test
    fun oneRenderRunsAtATimeAndACancelledWaitLeavesTheLane() {
        val f = features()
        inner.hold = CountDownLatch(1)
        val holder = thread { f.photo(1, ID, 0, W, H, null) }
        assertTrue(inner.entered.await(WAIT_S, TimeUnit.SECONDS))
        val first = CancellationSignal()
        var firstGot: ArtFile? = file(byteArrayOf(9))
        val a = thread { firstGot = f.photo(1, ID2, 0, W, H, first) }
        val b = thread { f.photo(1, ID3, 0, W, H, CancellationSignal()) }
        first.cancel()
        a.join(WAIT_S * MS)
        assertTrue(!a.isAlive)
        assertNull(firstGot)
        assertTrue(parked(b))
        assertEquals(listOf(ID), inner.renders)
        inner.hold?.countDown()
        holder.join(WAIT_S * MS)
        b.join(WAIT_S * MS)
        assertEquals(listOf(ID, ID3), inner.renders)
    }

    @Test
    fun theSwitchOffKeepsItAnswersNoneAndReadsNoCard() {
        val f = features()
        assertTrue(f.items().contains(Item.PhotoState(true, 0)))
        f.post(3, Call.ArtistPhoto(false))
        val done = seen.indexOfFirst { it is NativeEvent.Done && it.id == 3L }
        assertEquals(Reply.Done, (seen[done] as NativeEvent.Done).reply)
        assertEquals(Item.PhotoState(false, 1), (seen[done - 1] as NativeEvent.Change).item)
        assertEquals(listOf(false), kept)
        assertTrue(inner.posted.isEmpty())
        inner.artists = PhotoArtists(listOf(PhotoArtist("B", "", 2, card(0, CardTier.Artist, 1), "")), emptyList())
        assertEquals(Answer.Photo(null), f.query(4, Query.Photo(7)))
        assertNull(f.photo(4, ID, 0, W, H, null))
        assertTrue(inner.asked.isEmpty() && inner.renders.isEmpty())
        assertTrue(features(on = false).items().contains(Item.PhotoState(false, 0)))
        f.post(5, Call.ArtistPhoto(true))
        assertEquals(Item.PhotoState(true, 2), photoStates().last())
    }

    @Test
    fun rootsGenerationsMarksAndStaleOutcomesRaiseTheRevision() {
        val f = features()
        inner.emit(NativeEvent.Change(Item.Roots(listOf(Root(0, "content://tree/a", true)))))
        assertEquals(Item.PhotoState(true, 1), photoStates().last())
        inner.emit(NativeEvent.Change(Item.Generation(2, true)))
        assertEquals(Item.PhotoState(true, 2), photoStates().last())
        inner.res = PhotoRes.Undecodable
        inner.marked = true
        assertNull(f.photo(2, ID, 0, W, H, null))
        assertEquals(Item.PhotoState(true, 3), photoStates().last())
        inner.marked = false
        inner.res = PhotoRes.Stale
        assertNull(f.photo(2, ID, 0, W, H, null))
        assertEquals(Item.PhotoState(true, 4), photoStates().last())
        inner.res = PhotoRes.Io
        assertNull(f.photo(2, ID, 0, W, H, null))
        assertEquals(4, photoStates().size)
        assertTrue(lines.contains("photo card 0123456789abcdef io"))
    }

    @Test
    fun theProviderServesAPhotoUriByItsThreeArgumentOpenAndRefusesAnExpiredGeneration() {
        val bytes = byteArrayOf(4, 5, 6, 7)
        val native = object : Native by inner {
            override fun photo(generation: Long, id: String, crc: Long, w: Int, h: Int, signal: CancellationSignal?): ArtFile? =
                if (generation == 1L && id == ID && crc == 9L && w == W && h == H) file(bytes) else null
        }
        val cmd = Executors.newSingleThreadExecutor()
        val pub = Executors.newSingleThreadExecutor()
        val scope = CoroutineScope(SupervisorJob())
        try {
            val engine = FuneEngine(native, scope, { 0L }, cmd.asCoroutineDispatcher(), pub.asCoroutineDispatcher(), 60_000, 1)
            val provider = LibraryProvider().apply { this.engine = engine }
            val ref = PhotoRef(ID, 9, "B", "", "", "")
            val afd = checkNotNull(provider.openAssetFile(Wire.photo(AUTH, engine.generation, ref, W, H), "r", CancellationSignal()))
            val got = FileInputStream(afd.fileDescriptor).use { it.readBytes() }
            afd.close()
            assertArrayEquals(bytes, got)
            val gone = 2L shl 32 or 1
            val e = runCatching { provider.openAssetFile(Wire.photo(AUTH, gone, ref, W, H), "r", null) }.exceptionOrNull()
            assertTrue(e is FileNotFoundException)
            assertEquals(Wire.expiredMessage(gone), e?.message)
            assertNull(provider.openAssetFile(Wire.art(AUTH, engine.generation, ArtRef.Cover(1, "cover.jpg"), 300), "r", null))
        } finally {
            scope.cancel()
            cmd.shutdownNow()
            pub.shutdownNow()
        }
    }

    @Test
    fun aPickFileThatWillNotWriteFailsAsAMissWithItsLogLine() {
        val native = object : Native by inner {
            override fun pickPreview(tile: Boolean, id: Long, n: Int): ByteArray? = byteArrayOf(4, 5)
        }
        val cmd = Executors.newSingleThreadExecutor()
        val pub = Executors.newSingleThreadExecutor()
        val scope = CoroutineScope(SupervisorJob())
        try {
            val engine = FuneEngine(native, scope, { 0L }, cmd.asCoroutineDispatcher(), pub.asCoroutineDispatcher(), 60_000, 1)
            val provider = LibraryProvider().apply {
                this.engine = engine
                log = { lines += it }
                pickDir = File(tmp.root, "gone")
            }
            val e = runCatching { provider.openAssetFile(Wire.offer(AUTH, 5, 0), "r", null) }.exceptionOrNull()
            assertTrue("a pick file that will not write fails as a miss", e is FileNotFoundException)
            assertTrue(lines.toString(), lines.single().startsWith("pick file: java.io.IOException"))
        } finally {
            scope.cancel()
            cmd.shutdownNow()
            pub.shutdownNow()
        }
    }

    private inner class Stub : Native {
        val posted = CopyOnWriteArrayList<Pair<Long, Call>>()
        val asked = CopyOnWriteArrayList<Pair<Long?, String?>>()
        val renders = CopyOnWriteArrayList<String>()
        val entered = CountDownLatch(1)
        private var sink: (NativeEvent) -> Unit = {}

        @Volatile
        var artists = PhotoArtists(emptyList(), emptyList())

        @Volatile
        var kept: ArtFile? = null

        @Volatile
        var res = PhotoRes.Ok

        @Volatile
        var marked = false

        @Volatile
        var hold: CountDownLatch? = null

        fun emit(e: NativeEvent) = sink(e)

        override fun listen(sink: (NativeEvent) -> Unit) {
            this.sink = sink
        }

        override fun post(id: Long, call: Call) {
            posted += id to call
            sink(NativeEvent.Done(id, Reply.Done))
        }

        override fun duck(on: Boolean) {}

        override fun state(): PlayerState = PlayerState()

        override fun items(): List<Item> = listOf(Item.Generation(1, true))

        override fun query(generation: Long, query: Query): Answer = Answer.Text(null)

        override fun art(generation: Long, ref: ArtRef, maxSide: Int): ArtFile? = null

        override fun photoArtists(generation: Long, track: Long?, text: String?): PhotoArtists {
            asked += track to text
            return artists
        }

        override fun photoKept(id: String, crc: Long, w: Int, h: Int): ArtFile? = kept

        override fun photoFile(id: String, crc: Long, w: Int, h: Int, signal: CancellationSignal?): PhotoFile {
            renders += id
            entered.countDown()
            hold?.await(WAIT_S, TimeUnit.SECONDS)
            return PhotoFile(res, marked, if (res == PhotoRes.Ok) file(byteArrayOf(1)) else null)
        }
    }

    private companion object {
        const val ID = "card r0 artist 0123456789abcdef 700 1700000000 65535 65535"
        const val ID2 = "card r0 artist 1123456789abcdef 700 1700000000 65535 65535"
        const val ID3 = "card r0 artist 2123456789abcdef 700 1700000000 65535 65535"
        const val AUTH = "net.seilent.funeplayer.library"
        const val W = 1080
        const val H = 1920
        const val WAIT_S = 5L
        const val MS = 1000L
    }
}
