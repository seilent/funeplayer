package net.seilent.funeplayer.settings

import android.content.Context
import android.media.ExifInterface
import android.net.Uri
import net.seilent.funekit.artist.ArtistArt
import net.seilent.funekit.artist.Backdrop
import net.seilent.funekit.artist.Rect
import net.seilent.funeplayer.engine.BitmapCodec
import net.seilent.funeplayer.wire.Wire
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

object GalleryRead {
    sealed interface Staged {
        class Ok(val name: String) : Staged

        data object NotImage : Staged
    }

    val MAX_SIDE = maxOf(ArtistArt.PICK_W, ArtistArt.PICK_H) * 4
    private const val READ = "gallery read:"
    private val seq = AtomicLong(System.currentTimeMillis())

    fun stage(context: Context, uri: Uri, log: (String) -> Unit): Staged? {
        val src = try {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        } catch (e: IOException) {
            log("$READ $e")
            null
        } catch (e: SecurityException) {
            log("$READ $e")
            null
        } ?: return null
        val jpeg = jpeg(src, log) ?: return Staged.NotImage
        val dir = File(context.cacheDir, Wire.PICKIN)
        dir.listFiles()?.forEach { it.delete() }
        val name = "${seq.incrementAndGet()}.jpg"
        return try {
            dir.mkdirs()
            File(dir, name).writeBytes(jpeg)
            Staged.Ok(name)
        } catch (e: IOException) {
            log("$READ $e")
            null
        }
    }

    fun jpeg(src: ByteArray, log: (String) -> Unit): ByteArray? {
        val p = BitmapCodec(log).upright(src, MAX_SIDE, orientation(src)) ?: return null
        try {
            return p.jpeg(Rect(0, 0, p.w, p.h), p.w, p.h, Backdrop.qualities.first())
        } finally {
            p.release()
        }
    }

    private fun orientation(src: ByteArray): Int = try {
        ExifInterface(ByteArrayInputStream(src)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (e: IOException) {
        ExifInterface.ORIENTATION_NORMAL
    }
}
