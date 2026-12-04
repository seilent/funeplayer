package net.seilent.funeplayer.client

import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.ParcelFileDescriptor
import net.seilent.funeplayer.engine.ArtScale
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ArtScaleTest {
    @get:Rule
    val dir = TemporaryFolder()

    private fun picture(w: Int, h: Int, format: Bitmap.CompressFormat, color: Int): ByteArray {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        b.eraseColor(color)
        return ByteArrayOutputStream().also { b.compress(format, 100, it) }.toByteArray()
    }

    private fun padded(bytes: ByteArray): File = dir.newFile().apply { writeBytes(ByteArray(PAD) + bytes + ByteArray(PAD)) }

    private fun open(f: File): ParcelFileDescriptor = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)

    private fun bounds(b: ByteArray): BitmapFactory.Options = BitmapFactory.Options().apply {
        inJustDecodeBounds = true
        BitmapFactory.decodeByteArray(b, 0, b.size, this)
    }

    @Test
    fun anOpaqueCopyIsJpegAndATranslucentOneIsPngWithTheShorterSideAtTheSide() {
        val opaque = picture(600, 300, Bitmap.CompressFormat.JPEG, Color.BLUE)
        val jpeg = bounds(checkNotNull(ArtScale.copy(open(padded(opaque)), PAD.toLong(), opaque.size.toLong(), 77)))
        assertEquals("image/jpeg", jpeg.outMimeType)
        assertEquals(154, jpeg.outWidth)
        assertEquals(77, jpeg.outHeight)
        val translucent = picture(300, 600, Bitmap.CompressFormat.PNG, Color.argb(128, 0, 0, 255))
        val png = bounds(checkNotNull(ArtScale.copy(open(padded(translucent)), PAD.toLong(), translucent.size.toLong(), 77)))
        assertEquals("image/png", png.outMimeType)
        assertEquals(77, png.outWidth)
        assertEquals(154, png.outHeight)
    }

    @Test
    fun aPictureWithinTheSideFitsAndOneThatDoesNotDecodeIsEmpty() {
        val small = picture(77, 120, Bitmap.CompressFormat.PNG, Color.RED)
        assertNull(ArtScale.copy(open(padded(small)), PAD.toLong(), small.size.toLong(), 77))
        val junk = byteArrayOf(1, 2, 3, 4)
        assertEquals(0, checkNotNull(ArtScale.copy(open(padded(junk)), PAD.toLong(), junk.size.toLong(), 77)).size)
    }

    @Test
    fun aCopyReadsOnlyItsRegionOfTheFile() {
        val first = picture(600, 300, Bitmap.CompressFormat.PNG, Color.RED)
        val second = picture(900, 900, Bitmap.CompressFormat.PNG, Color.BLUE)
        val f = dir.newFile().apply { writeBytes(ByteArray(PAD) + first + second) }
        val copy = bounds(checkNotNull(ArtScale.copy(open(f), PAD.toLong(), first.size.toLong(), 77)))
        assertEquals(154, copy.outWidth)
        assertEquals(77, copy.outHeight)
        assertEquals(0, checkNotNull(ArtScale.copy(open(f), PAD.toLong(), SIGNATURE, 77)).size)
        val tail = bounds(checkNotNull(ArtScale.copy(open(f), PAD.toLong() + first.size, AssetFileDescriptor.UNKNOWN_LENGTH, 77)))
        assertEquals(77, tail.outWidth)
    }

    @Test
    fun theNotificationFormBoundsTheLongerSide() {
        val wide = picture(640, 400, Bitmap.CompressFormat.JPEG, Color.GREEN)
        val out = checkNotNull(ArtScale.scaled(wide, 320, shorter = false))
        assertEquals(320, out.width)
        assertEquals(200, out.height)
        assertNull(ArtScale.scaled(picture(320, 100, Bitmap.CompressFormat.JPEG, Color.GREEN), 320, shorter = false))
    }

    @Test
    fun aReadIsPositionalAndUnknownLengthReadsToTheEnd() {
        val bytes = ByteArray(40) { it.toByte() }
        val f = padded(bytes)
        val held = open(f)
        val input = FileInputStream(held.fileDescriptor)
        input.channel.position(3)
        assertArrayEquals(bytes, ArtScale.read(held.dup(), PAD.toLong(), bytes.size.toLong()))
        assertEquals(3L, input.channel.position())
        held.close()
        assertArrayEquals(bytes + ByteArray(PAD), ArtScale.read(open(f), PAD.toLong(), AssetFileDescriptor.UNKNOWN_LENGTH))
    }

    private companion object {
        const val PAD = 11
        const val SIGNATURE = 8L
    }
}
