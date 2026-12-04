package net.seilent.funeplayer.engine

import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import kotlin.math.roundToInt
import kotlin.math.roundToLong

object ArtScale {
    private class Region(
        private val source: (ByteBuffer, Long) -> Int,
        private var at: Long,
        private val end: Long,
        private val sum: CRC32? = null,
        private val kept: ByteArrayOutputStream? = null,
    ) : InputStream() {
        var error: IOException? = null
        var count = 0L

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and BYTE
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (at >= end) return -1
            val n = try {
                source(ByteBuffer.wrap(b, off, minOf(len.toLong(), end - at).toInt()), at)
            } catch (e: IOException) {
                error = e
                throw e
            }
            if (n < 0) return -1
            at += n
            count += n
            sum?.update(b, off, n)
            kept?.write(b, off, n)
            return n
        }

        fun drain() {
            val b = ByteArray(BUFFER)
            try {
                while (read(b, 0, b.size) >= 0) Unit
            } catch (e: IOException) {
                error = error ?: e
            }
        }
    }

    internal interface Frames {
        val width: Int
        val height: Int

        fun region(r: Rect, sample: Int): Bitmap?

        fun recycle()
    }

    private class Regions(private val d: BitmapRegionDecoder) : Frames {
        override val width: Int get() = d.width

        override val height: Int get() = d.height

        override fun region(r: Rect, sample: Int): Bitmap? = d.decodeRegion(
            r,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            },
        )

        override fun recycle() = d.recycle()
    }

    class Shot(val res: PhotoRes, val bytes: ByteArray = NONE, val error: Throwable? = null)

    fun read(fd: ParcelFileDescriptor, offset: Long, length: Long): ByteArray = ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
        if (length == AssetFileDescriptor.UNKNOWN_LENGTH) {
            input.channel.position(offset)
            input.readBytes()
        } else {
            val b = ByteBuffer.allocate(length.toInt())
            while (b.hasRemaining()) if (input.channel.read(b, offset + b.position()) < 0) throw EOFException()
            b.array()
        }
    }

    fun scaled(bytes: ByteArray, side: Int, shorter: Boolean): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        return sampled(bounds, side, shorter) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }
    }

    fun encode(b: Bitmap, format: Bitmap.CompressFormat, quality: Int): ByteArray = ByteArrayOutputStream().use { s ->
        b.compress(format, quality, s)
        b.recycle()
        s.toByteArray()
    }

    fun copy(fd: ParcelFileDescriptor, offset: Long, length: Long, side: Int): ByteArray? = ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
        val channel = input.channel
        val end = if (length == AssetFileDescriptor.UNKNOWN_LENGTH) channel.size() else offset + length
        val decode = { o: BitmapFactory.Options ->
            val r = Region({ b, at -> channel.read(b, at) }, offset, end)
            val b = BitmapFactory.decodeStream(BufferedInputStream(r, BUFFER), null, o)
            r.error?.let { throw it }
            b
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        decode(bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@use NONE
        if (minOf(bounds.outWidth, bounds.outHeight) <= side) return@use null
        val out = sampled(bounds, side, shorter = true, decode) ?: return@use NONE
        if (out.hasAlpha()) encode(out, Bitmap.CompressFormat.PNG, 0) else encode(out, Bitmap.CompressFormat.JPEG, QUALITY)
    }

    fun photo(fd: ParcelFileDescriptor, size: Long, crc: Long, fx: Int, fy: Int, w: Int, h: Int, whole: Boolean, cut: () -> Boolean) =
        ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
            val channel = input.channel
            photo({ b, at -> channel.read(b, at) }, size, crc, fx, fy, w, h, whole, cut) { regions(it) }
        }

    internal fun photo(
        source: (ByteBuffer, Long) -> Int,
        size: Long,
        crc: Long,
        fx: Int,
        fy: Int,
        w: Int,
        h: Int,
        whole: Boolean,
        cut: () -> Boolean,
        frames: (InputStream) -> Frames,
    ): Shot {
        val sum = CRC32()
        val kept = if (whole) ByteArrayOutputStream(size.toInt()) else null
        val r = Region(source, 0, size, sum, kept)
        var f: Frames? = null
        try {
            if (cut()) return Shot(PhotoRes.Cut)
            val opened = try {
                frames(BufferedInputStream(r, BUFFER))
            } catch (e: IOException) {
                null
            }
            f = opened
            r.drain()
            r.error?.let { return Shot(PhotoRes.Io, error = it) }
            if (r.count != size || (crc != 0L && sum.value != crc)) return Shot(PhotoRes.Torn)
            if (opened == null || opened.width <= 0 || opened.height <= 0) return Shot(PhotoRes.Undecodable)
            val iw = opened.width.toLong()
            val ih = opened.height.toLong()
            if (iw > MAX_SIDE || ih > MAX_SIDE) return Shot(PhotoRes.Refused)
            if (kept != null) {
                if (cut()) return Shot(PhotoRes.Cut)
                val frame = opened.region(Rect(0, 0, iw.toInt(), ih.toInt()), 1) ?: return Shot(PhotoRes.Undecodable)
                frame.recycle()
                return Shot(PhotoRes.Ok, kept.toByteArray())
            }
            var cw = iw
            var ch = ih
            if (iw * h > ih * w) cw = maxOf(1L, (ih * w + h / 2) / h) else ch = maxOf(1L, (iw * h + w / 2) / w)
            val cx = if (fx <= FOCUS_MAX) fx * iw.toDouble() / FOCUS_MAX else iw / 2.0
            val cy = if (fy <= FOCUS_MAX) fy * ih.toDouble() / FOCUS_MAX else ih / THIRD
            val x0 = (cx - cw / 2.0).roundToLong().coerceIn(0L, iw - cw)
            val y0 = (cy - ch / 2.0).roundToLong().coerceIn(0L, ih - ch)
            var sample = 1
            while (cw / (sample * 2) >= w && ch / (sample * 2) >= h) sample *= 2
            if (cut()) return Shot(PhotoRes.Cut)
            val part = opened.region(Rect(x0.toInt(), y0.toInt(), (x0 + cw).toInt(), (y0 + ch).toInt()), sample)
                ?: return Shot(PhotoRes.Undecodable)
            if (cut()) {
                part.recycle()
                return Shot(PhotoRes.Cut)
            }
            val out = Bitmap.createScaledBitmap(part, w, h, true)
            if (out !== part) part.recycle()
            if (cut()) {
                out.recycle()
                return Shot(PhotoRes.Cut)
            }
            return Shot(PhotoRes.Ok, encode(out, Bitmap.CompressFormat.JPEG, PHOTO_QUALITY))
        } catch (e: RuntimeException) {
            return Shot(PhotoRes.Error, error = e)
        } catch (e: OutOfMemoryError) {
            return Shot(PhotoRes.Error, error = e)
        } finally {
            f?.recycle()
        }
    }

    @Suppress("DEPRECATION")
    internal fun regions(s: InputStream): Frames =
        Regions(BitmapRegionDecoder.newInstance(s, false) ?: throw IOException("no region decoder"))

    private fun sampled(bounds: BitmapFactory.Options, side: Int, shorter: Boolean, decode: (BitmapFactory.Options) -> Bitmap?): Bitmap? {
        val measured = measure(bounds.outWidth, bounds.outHeight, shorter)
        if (measured <= side) return null
        var sample = 1
        while (measured / (sample shl 1) >= side) sample = sample shl 1
        val src = decode(BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val scale = side.toFloat() / measure(src.width, src.height, shorter)
        val out = Bitmap.createScaledBitmap(src, (src.width * scale).roundToInt().coerceAtLeast(1), (src.height * scale).roundToInt().coerceAtLeast(1), true)
        if (out !== src) src.recycle()
        return out
    }

    private fun measure(w: Int, h: Int, shorter: Boolean): Int = if (shorter) minOf(w, h) else maxOf(w, h)

    private const val QUALITY = 85
    private const val PHOTO_QUALITY = 90
    private const val MAX_SIDE = 8192
    private const val FOCUS_MAX = 1000
    private const val THIRD = 3.0
    private const val BUFFER = 64 shl 10
    private const val BYTE = 0xff
    private val NONE = ByteArray(0)
}
