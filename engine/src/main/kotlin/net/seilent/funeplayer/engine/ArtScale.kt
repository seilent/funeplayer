package net.seilent.funeplayer.engine

import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import net.seilent.funekit.core.ArtBound
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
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

    internal data class ArtRead(val sample: Int, val bands: Int) {
        companion object {
            fun of(w: Int, h: Int, mime: String?, interlaced: Boolean, progressive: Boolean, length: Long, side: Int, shorter: Boolean): ArtRead {
                val m = measure(w, h, shorter)
                val today = ArtBound.sample(m, side)
                val detail = if (mime == ArtBound.JPEG) minOf(today, DCT_MAX) else 1
                if (ArtBound.pixels(w, h, detail) <= SMALL) return ArtRead(detail, 1)
                val copy = span(w, side, m).toLong() * span(h, side, m)
                val open = length * if (mime == ArtBound.JPEG) JPEG_OPEN else STREAM_OPEN
                fun one(s: Int) = (ArtBound.pixels(w, h, s) + copy) * PIXEL + W_OVER + (if (interlaced) ADAM7 * w * h else 0.0) +
                    if (progressive) PROGRESSIVE_W * w * h else 0.0
                fun least(s: Int): Pair<ArtRead, Double> {
                    val single = ArtRead(s, 1) to one(s)
                    val n = minOf(MAX_BANDS.toLong(), (ArtBound.pixels(w, h, s) + copy - 1) / copy).toInt()
                    if (n < 2 || mime !in ArtBound.REGIONS) return single
                    val band = (w / s).toDouble() * ((h / s + n - 1) / n) * PIXEL * if (interlaced) 2 else 1
                    val banded = band + copy * PIXEL + B_OVER + open + if (progressive) PROGRESSIVE_B * w * h else 0.0
                    return if (banded < single.second) ArtRead(s, n) to banded else single
                }
                val d = least(detail)
                return if (d.second <= one(today)) d.first else least(today).first
            }
        }
    }

    private class ArtBox(private val w: Int, h: Int, private val ow: Int, private val oh: Int, private val alpha: Boolean) {
        private val cw: Int
        private val ch: Int
        private val x0: Int
        private val y0: Int
        private val bin: IntArray
        private val count = IntArray(ow)
        private val sum = LongArray(ow * CHANNELS)
        private val line = IntArray(ow)
        private val chunk = IntArray(w * CHUNK)
        private var cur = -1
        private var n = 0

        init {
            if (w.toLong() * oh >= h.toLong() * ow) {
                ch = h
                cw = (h.toLong() * ow / oh).toInt()
            } else {
                cw = w
                ch = (w.toLong() * oh / ow).toInt()
            }
            x0 = (w - cw) / 2
            y0 = (h - ch) / 2
            bin = IntArray(cw) { (it.toLong() * ow / cw).toInt() }
            for (b in bin) count[b]++
        }

        val copy: Bitmap = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888)

        fun rows(b: Bitmap, from: Int) {
            for (r in 0 until b.height step CHUNK) {
                val k = minOf(CHUNK, b.height - r)
                b.getPixels(chunk, 0, w, 0, r, w, k)
                for (j in 0 until k) row(from + r + j, j * w)
            }
        }

        private fun row(y: Int, at: Int) {
            if (y < y0 || y >= y0 + ch) return
            val by = ((y - y0).toLong() * oh / ch).toInt()
            if (by != cur) {
                if (cur >= 0) flush()
                cur = by
                n = 0
                sum.fill(0)
            }
            n++
            if (alpha) {
                for (x in 0 until cw) {
                    val v = chunk[at + x0 + x]
                    val a = (v ushr 24).toLong()
                    val d = bin[x] * CHANNELS
                    sum[d] += (v shr 16 and BYTE) * a
                    sum[d + 1] += (v shr 8 and BYTE) * a
                    sum[d + 2] += (v and BYTE) * a
                    sum[d + 3] += a
                }
            } else {
                for (x in 0 until cw) {
                    val v = chunk[at + x0 + x]
                    val d = bin[x] * CHANNELS
                    sum[d] += v shr 16 and BYTE
                    sum[d + 1] += v shr 8 and BYTE
                    sum[d + 2] += v and BYTE
                }
            }
        }

        private fun flush() {
            for (x in 0 until ow) {
                val d = x * CHANNELS
                val k = count[x].toLong() * n
                val q = if (alpha) sum[d + 3] else k
                val a = if (alpha) ((q + k / 2) / k).toInt() else BYTE
                line[x] = if (q == 0L) 0 else (a shl 24) or (mean(d, q) shl 16) or (mean(d + 1, q) shl 8) or mean(d + 2, q)
            }
            copy.setPixels(line, 0, ow, 0, cur, ow, 1)
        }

        private fun mean(i: Int, q: Long): Int = ((sum[i] + q / 2) / q).toInt()

        fun finish(): Bitmap {
            if (cur >= 0) flush()
            copy.setHasAlpha(alpha)
            return copy
        }

        companion object {
            fun of(w: Int, h: Int, side: Int, shorter: Boolean, alpha: Boolean): ArtBox? {
                val m = measure(w, h, shorter)
                return if (m < side) null else ArtBox(w, h, span(w, side, m), span(h, side, m), alpha)
            }
        }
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

    fun scaled(bytes: ByteArray, side: Int, shorter: Boolean): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        if (ArtBound.refused(bounds.outWidth, bounds.outHeight, bounds.outMimeType, bytes)) return null
        val box = minOf(side, measure(bounds.outWidth, bounds.outHeight, shorter))
        val read = pick(bounds, bytes.size.toLong(), box, shorter) { if (it < bytes.size) bytes[it.toInt()].toInt() and BYTE else -1 }
        val out = boxed(read, bounds.outWidth, bounds.outHeight, box, shorter, { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }) {
            regions(ByteArrayInputStream(bytes))
        } ?: return null
        return encoded(out).takeIf { it.isNotEmpty() }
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
            r.error?.let {
                b?.recycle()
                throw it
            }
            b
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        decode(bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return@use NONE
        if (minOf(w, h) <= side) return@use null
        val frames = {
            val r = Region({ b, at -> channel.read(b, at) }, offset, end)
            val f = regions(BufferedInputStream(r, BUFFER))
            r.error?.let {
                f.recycle()
                throw it
            }
            f
        }
        val one = ByteBuffer.allocate(1)
        val at: (Long) -> Int = {
            one.clear()
            if (offset + it < end && channel.read(one, offset + it) == 1) one.get(0).toInt() and BYTE else -1
        }
        if (ArtBound.long(w, h)) {
            if (ArtBound.refused(w, h, bounds.outMimeType, at) || end - offset > PICTURE_CAP) return@use NONE
            return@use encoded(centre(w, h, side, frames) ?: return@use NONE)
        }
        val read = pick(bounds, end - offset, side, true, at)
        val out = boxed(read, w, h, side, true, decode, frames) ?: return@use NONE
        encoded(out)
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

    private fun encoded(b: Bitmap): ByteArray = ByteArrayOutputStream().use { s ->
        val png = b.hasAlpha()
        val ok = b.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, if (png) 0 else QUALITY, s)
        b.recycle()
        if (ok) s.toByteArray() else NONE
    }

    private fun pick(bounds: BitmapFactory.Options, length: Long, side: Int, shorter: Boolean, at: (Long) -> Int): ArtRead {
        val mime = bounds.outMimeType
        return ArtRead.of(bounds.outWidth, bounds.outHeight, mime, ArtBound.interlaced(mime, at), ArtBound.progressive(mime, at), length, side, shorter)
    }

    private fun boxed(read: ArtRead, w: Int, h: Int, side: Int, shorter: Boolean, decode: (BitmapFactory.Options) -> Bitmap?, frames: () -> Frames): Bitmap? {
        val s = read.sample
        var box: ArtBox? = null
        try {
            if (read.bands == 1) {
                val src = decode(BitmapFactory.Options().apply { inSampleSize = s }) ?: return null
                try {
                    val b = ArtBox.of(src.width, src.height, side, shorter, src.hasAlpha()) ?: return null
                    box = b
                    b.rows(src, 0)
                } finally {
                    src.recycle()
                }
            } else {
                val f = frames()
                try {
                    val step = maxOf(s, 2)
                    var y = 0
                    for (i in 0 until read.bands) {
                        val top = (i.toLong() * h / read.bands / step * step).toInt()
                        val bottom = if (i + 1 == read.bands) h else ((i + 1).toLong() * h / read.bands / step * step).toInt()
                        val band = f.region(Rect(0, top, w, bottom), s) ?: return null
                        try {
                            if (band.width != w / s || band.height != (bottom - top) / s) return null
                            val b = box ?: ArtBox.of(w / s, h / s, side, shorter, band.hasAlpha()) ?: return null
                            box = b
                            b.rows(band, y)
                            y += band.height
                        } finally {
                            band.recycle()
                        }
                    }
                } finally {
                    f.recycle()
                }
            }
            val out = box?.finish()
            box = null
            return out
        } finally {
            box?.copy?.recycle()
        }
    }

    private fun centre(w: Int, h: Int, side: Int, frames: () -> Frames): Bitmap? {
        val c = minOf(w, h)
        val x0 = (w - c) / 2
        val y0 = (h - c) / 2
        var box: ArtBox? = null
        try {
            val f = frames()
            try {
                val part = f.region(Rect(x0, y0, x0 + c, y0 + c), ArtBound.sample(c, side)) ?: return null
                try {
                    if (minOf(part.width, part.height) < side) return null
                    val b = ArtBox(part.width, part.height, side, side, part.hasAlpha())
                    box = b
                    b.rows(part, 0)
                } finally {
                    part.recycle()
                }
            } finally {
                f.recycle()
            }
            val out = box.finish()
            box = null
            return out
        } finally {
            box?.copy?.recycle()
        }
    }

    private fun measure(w: Int, h: Int, shorter: Boolean): Int = if (shorter) minOf(w, h) else maxOf(w, h)

    private fun span(d: Int, side: Int, m: Int): Int = ((d.toLong() * side + m / 2) / m).toInt().coerceAtLeast(1)

    private const val QUALITY = 85
    private const val PHOTO_QUALITY = 90
    private const val MAX_SIDE = 8192
    private const val FOCUS_MAX = 1000
    private const val THIRD = 3.0
    private const val BUFFER = 64 shl 10
    private const val BYTE = 0xff
    private const val DCT_MAX = 8
    private const val SMALL = 1L shl 20
    private const val MAX_BANDS = 4
    private const val PIXEL = 4
    private const val MIB = 1 shl 20
    private const val W_OVER = 2.0 * MIB
    private const val B_OVER = 7.0 * MIB
    private const val ADAM7 = 2.33
    private const val PROGRESSIVE_W = 2.2
    private const val PROGRESSIVE_B = 2.7
    private const val JPEG_OPEN = 2.64
    private const val STREAM_OPEN = 3.0
    private const val CHUNK = 16
    private const val CHANNELS = 4
    private const val PICTURE_CAP = 16L shl 20
    private val NONE = ByteArray(0)
}
