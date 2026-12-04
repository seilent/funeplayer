package net.seilent.funeplayer.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import javax.imageio.ImageIO

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArtScalePhotoTest {
    @get:Rule
    val dir = TemporaryFolder()

    private class Frames(
        override val width: Int,
        override val height: Int,
        private val fail: Throwable? = null,
        private val after: () -> Unit = {},
        private val none: Boolean = false,
    ) : ArtScale.Frames {
        val asked = mutableListOf<Pair<Rect, Int>>()

        override fun region(r: Rect, sample: Int): Bitmap? {
            asked += Rect(r) to sample
            fail?.let { throw it }
            after()
            return if (none) null else Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        }

        override fun recycle() {}
    }

    private class Recording(private val real: ArtScale.Frames) : ArtScale.Frames by real {
        val asked = mutableListOf<Pair<Rect, Int>>()

        override fun region(r: Rect, sample: Int): Bitmap? {
            asked += Rect(r) to sample
            return real.region(r, sample)
        }
    }

    private fun jpeg(w: Int, h: Int): ByteArray =
        ByteArrayOutputStream().also { ImageIO.write(BufferedImage(w, h, BufferedImage.TYPE_INT_RGB), "jpg", it) }.toByteArray()

    private fun crc(b: ByteArray): Long = CRC32().apply { update(b) }.value

    private fun reader(b: ByteArray, failAt: Long = -1, endAt: Long = b.size.toLong()): (ByteBuffer, Long) -> Int = { buf, at ->
        if (failAt in 0..at) throw IOException("read failed at $at")
        if (at >= endAt) {
            -1
        } else {
            val n = minOf(buf.remaining().toLong(), endAt - at, CHUNK).toInt()
            buf.put(b, at.toInt(), n)
            n
        }
    }

    private fun bytes(n: Int): ByteArray = ByteArray(n) { (it * 7).toByte() }

    private fun taking(n: Int, frames: ArtScale.Frames): (InputStream) -> ArtScale.Frames = { s ->
        s.readNBytes(n)
        frames
    }

    private fun shot(
        b: ByteArray,
        frames: (InputStream) -> ArtScale.Frames,
        fx: Int = NONE,
        fy: Int = NONE,
        whole: Boolean = false,
        cut: () -> Boolean = { false },
        crc: Long = crc(b),
        source: (ByteBuffer, Long) -> Int = reader(b),
    ): ArtScale.Shot = ArtScale.photo(source, b.size.toLong(), crc, fx, fy, W, H, whole, cut, frames)

    @Test
    fun aCardPhotoCropsByTheFocusAndScalesToTheScreenAtSample2() {
        val b = jpeg(3000, 4000)
        var rec: Recording? = null
        val f = dir.newFile().apply { writeBytes(b) }
        val fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        val viaFd = ArtScale.photo(fd, b.size.toLong(), crc(b), 200, 800, W, H, false) { false }
        assertEquals(PhotoRes.Ok, viaFd.res)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(viaFd.bytes, 0, viaFd.bytes.size, bounds)
        assertEquals("image/jpeg", bounds.outMimeType)
        assertEquals(W to H, bounds.outWidth to bounds.outHeight)
        val s = shot(b, { Recording(ArtScale.regions(it)).also { r -> rec = r } }, 200, 800)
        assertEquals(PhotoRes.Ok, s.res)
        assertEquals(listOf(Rect(0, 0, 2250, 4000) to 2), rec?.asked)
    }

    @Test
    fun eachAxisTakesItsOwnFocusOrItsCentreAndThird() {
        val b = bytes(2000)
        val wide = Frames(4000, 2000)
        assertEquals(PhotoRes.Ok, shot(b, taking(100, wide), 200, NONE).res)
        assertEquals(listOf(Rect(238, 0, 1363, 2000) to 1), wide.asked)
        val tall = Frames(1000, 4000)
        assertEquals(PhotoRes.Ok, shot(b, taking(100, tall), 200, NONE).res)
        assertEquals(listOf(Rect(0, 444, 1000, 2222) to 1), tall.asked)
        val centred = Frames(4000, 2000)
        assertEquals(PhotoRes.Ok, shot(b, taking(100, centred), NONE, NONE).res)
        assertEquals(listOf(Rect(1438, 0, 2563, 2000) to 1), centred.asked)
        val third = Frames(1000, 4000)
        assertEquals(PhotoRes.Ok, shot(b, taking(100, third), NONE, NONE).res)
        assertEquals(listOf(Rect(0, 444, 1000, 2222) to 1), third.asked)
    }

    @Test
    fun aTallSourceDecodesOnlyItsCrop() {
        val frames = Frames(2000, 8192)
        assertEquals(PhotoRes.Ok, shot(bytes(3000), taking(100, frames)).res)
        assertEquals(listOf(Rect(0, 953, 2000, 4509) to 1), frames.asked)
    }

    @Test
    fun wholeBytesTheDecoderRefusesAreUndecodable() {
        val s = shot(bytes(3000), { s -> s.readNBytes(200).let { throw IOException("not a picture") } })
        assertEquals(PhotoRes.Undecodable, s.res)
    }

    @Test
    fun aReadErrorIsIoEvenWhenTheDecoderGivesUp() {
        val b = bytes(3000)
        val s = shot(b, { s -> s.readNBytes(3000).let { throw IOException("not a picture") } }, source = reader(b, failAt = 1000))
        assertEquals(PhotoRes.Io, s.res)
        assertTrue(s.error is IOException)
    }

    @Test
    fun aShortReadOrAnotherCrcIsTornAndBytesAfterTheEndAreRead() {
        val b = bytes(3000)
        assertEquals(PhotoRes.Torn, shot(b, taking(100, Frames(400, 800)), source = reader(b, endAt = 2000)).res)
        assertEquals(PhotoRes.Torn, shot(b, taking(100, Frames(400, 800)), crc = crc(b) xor 1).res)
        assertEquals(PhotoRes.Ok, shot(b, taking(100, Frames(400, 800))).res)
    }

    @Test
    fun aSideOver8192IsRefused() {
        assertEquals(PhotoRes.Refused, shot(bytes(3000), taking(100, Frames(9000, 100))).res)
    }

    @Test
    fun aSignalCancelledAfterTheRegionDecodeCuts() {
        var cancelled = false
        val s = shot(bytes(3000), taking(100, Frames(2000, 4000, after = { cancelled = true })), cut = { cancelled })
        assertEquals(PhotoRes.Cut, s.res)
        assertEquals(PhotoRes.Cut, shot(bytes(3000), taking(100, Frames(2000, 4000)), cut = { true }).res)
    }

    @Test
    fun anOutOfMemoryErrorIsAnErrorAndNeverThrows() {
        val s = shot(bytes(3000), taking(100, Frames(2000, 4000, fail = OutOfMemoryError("frame"))))
        assertEquals(PhotoRes.Error, s.res)
        assertTrue(s.error is OutOfMemoryError)
    }

    @Test
    fun anExactFrameReturnsItsOwnBytesOnceItDecodes() {
        val b = bytes(3000)
        val frames = Frames(W, H)
        val s = shot(b, taking(100, frames), whole = true)
        assertEquals(PhotoRes.Ok, s.res)
        assertArrayEquals(b, s.bytes)
        assertEquals(listOf(Rect(0, 0, W, H) to 1), frames.asked)
        assertEquals(PhotoRes.Undecodable, shot(b, taking(100, Frames(W, H, none = true)), whole = true).res)
    }

    private companion object {
        const val W = 1080
        const val H = 1920
        const val NONE = 0xFFFF
        const val CHUNK = 64L
    }
}
