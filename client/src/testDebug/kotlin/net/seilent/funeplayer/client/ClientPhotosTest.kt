package net.seilent.funeplayer.client

import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.seilent.funekit.api.Expired
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.engine.ArtFile
import net.seilent.funeplayer.engine.Native
import net.seilent.funeplayer.wire.Answer
import net.seilent.funeplayer.wire.PhotoCredit
import net.seilent.funeplayer.wire.PhotoRef
import net.seilent.funeplayer.wire.Query
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClientPhotosTest {
    private class Asked(val generation: Long, val id: String, val crc: Long, val w: Int, val h: Int, val signal: CancellationSignal?)

    private fun file(bytes: ByteArray): ArtFile {
        val f = File.createTempFile("photo", null, app.cacheDir).apply { writeBytes(bytes) }
        return ArtFile(ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY), 0, bytes.size.toLong()).also { f.delete() }
    }

    @Test
    fun bytesAskThePhotoUriAndAnExpiredGenerationRetriesOnTheNext() = runTest {
        val asked = CopyOnWriteArrayList<Asked>()
        val side = startPlayer(FakeSet.Main, 1) { n ->
            object : Native by n {
                override fun photo(generation: Long, id: String, crc: Long, w: Int, h: Int, signal: CancellationSignal?): ArtFile? {
                    asked += Asked(generation, id, crc, w, h, signal)
                    if (asked.size == 1) throw Expired(generation)
                    return file(BYTES)
                }
            }
        }
        val rig = connect(side)
        val c = rig.client
        val first = side.fake.library.generation.value
        val got = async { c.photos.bytes(REF, W, H) }
        runCurrent()
        assertFalse(got.isCompleted)
        side.fake.library.rescan()
        runCurrent()
        assertArrayEquals(BYTES, got.await())
        assertEquals(listOf(first, side.fake.library.generation.value), asked.map { it.generation })
        assertTrue(asked.all { it.id == REF.id && it.crc == REF.crc && it.w == W && it.h == H })
        assertTrue(first < side.fake.library.generation.value)
    }

    @Test
    fun aTileAndAnOfferPreviewReadThroughTheProvider() = runTest {
        val asked = CopyOnWriteArrayList<Triple<Boolean, Long, Int>>()
        val side = startPlayer(FakeSet.Main, 1) { fake ->
            object : Native by fake {
                override fun pickPreview(tile: Boolean, id: Long, n: Int): ByteArray? {
                    asked += Triple(tile, id, n)
                    return BYTES.takeIf { n == 0 }
                }
            }
        }
        val c = connect(side).client
        assertArrayEquals(BYTES, c.photos.tile(4, 0))
        assertArrayEquals(BYTES, c.photos.preview(5, 0))
        assertNull(c.photos.tile(4, 1))
        assertEquals(listOf(Triple(true, 4L, 0), Triple(false, 5L, 0), Triple(true, 4L, 1)), asked)
    }

    @Test
    fun theSwitchCrossesAndTheRevisionFollows() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val rig = connect(side)
        val c = rig.client
        assertTrue(c.photos.on.value)
        assertEquals(0L, c.photos.revision.value)
        c.photos.setOn(false)
        runCurrent()
        assertFalse(c.photos.on.value)
        assertEquals(1L, c.photos.revision.value)
        assertNull(c.photos.ref(Photos.Ask.Track(1)))
        assertNull(c.photos.ref(Photos.Ask.Artist("Mika")))
    }

    @Test
    fun aCancelledAskCancelsItsSignalAtOnceAndAFinishedAskLeavesItsSignal() = runTest {
        val asked = CopyOnWriteArrayList<Asked>()
        val side = startPlayer(FakeSet.Main, 1) { n ->
            object : Native by n {
                override fun photo(generation: Long, id: String, crc: Long, w: Int, h: Int, signal: CancellationSignal?): ArtFile? {
                    asked += Asked(generation, id, crc, w, h, signal)
                    if (id == DONE) return file(BYTES)
                    val until = System.nanoTime() + BOUND_NS
                    while (signal?.isCanceled != true && System.nanoTime() < until) Thread.sleep(POLL_MS)
                    return null
                }
            }
        }
        val rig = client(dispatcher = Dispatchers.IO)
        connect(rig, side)
        val c = rig.client
        val ask = launch(Dispatchers.Default) { c.photos.bytes(REF, W, H) }
        val until = System.nanoTime() + BOUND_NS
        while (asked.isEmpty() && System.nanoTime() < until) Thread.sleep(POLL_MS)
        assertEquals(1, asked.size)
        val t0 = System.nanoTime()
        ask.cancel()
        ask.join()
        val took = System.nanoTime() - t0
        assertTrue(asked[0].signal?.isCanceled == true)
        assertTrue("the open returned after ${took / MILLI} ms", took < BOUND_NS / 2)
        assertArrayEquals(BYTES, c.photos.bytes(REF.copy(id = DONE), W, H))
        assertFalse(asked[1].signal?.isCanceled == true)
    }

    @Test
    fun creditsAreReadInPagesUnderTheProviderBudgetUntilTheTotal() = runTest {
        val all = List(CREDITS) { i -> PhotoCredit("Artist %04d".format(i), "commons", "x".repeat(LONG), "CC BY 4.0", "https://commons.wikimedia.org/wiki/File:$i.jpg") }
        val asked = CopyOnWriteArrayList<Int>()
        val side = startPlayer(FakeSet.Main, 1) { n ->
            object : Native by n {
                override fun query(generation: Long, query: Query): Answer {
                    if (query !is Query.Credits) return n.query(generation, query)
                    asked += query.offset
                    val from = query.offset.coerceIn(0, all.size)
                    return Answer.Credits(from, all.size, all.subList(from, minOf(all.size, from + query.count)))
                }
            }
        }
        val rig = connect(side)
        assertEquals(all, rig.client.photos.credits())
        assertEquals(0, asked.first())
        assertEquals(asked.sorted(), asked)
        assertTrue("$asked", asked.any { it % FuneClient.PAGE_ROWS != 0 })
    }

    private companion object {
        const val CREDITS = 1200
        const val LONG = 4000
        const val W = 1080
        const val H = 1920
        const val DONE = "card r0 artist 1123456789abcdef 64 1700000000 65535 65535"
        const val BOUND_NS = 5_000_000_000L
        const val POLL_MS = 5L
        val BYTES = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)
        val REF = PhotoRef("card r0 artist 0123456789abcdef 64 1700000000 65535 65535", 9, "B", "commons", "Jane Doe", "")
    }
}
