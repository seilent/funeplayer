package net.seilent.funeplayer.widget

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

data class CoverState(val track: Long?, val title: String, val artist: String, val playing: Boolean, val art: Bitmap?) {
    companion object {
        val NONE = CoverState(null, "", "", false, null)
    }
}

class CoverSnap(val track: Long, val title: String, val artist: String, val side: Int, val art: String?)

class CoverStore(
    private val dir: File,
    private val log: (String, Throwable?) -> Unit,
    private val png: (Bitmap, FileOutputStream) -> Boolean = { b, out -> b.compress(Bitmap.CompressFormat.PNG, 0, out) },
    private val decode: (File) -> Bitmap? = ::decodePng,
) {
    fun read(): CoverState {
        val snap = File(dir, STATE).takeIf { it.isFile }?.let { parse(it.readText()) } ?: return CoverState.NONE
        val art = snap.art?.let { File(dir, it) }?.takeIf { it.isFile }?.let(decode)
        return CoverState(snap.track, snap.title, snap.artist, false, art)
    }

    fun write(s: CoverState, side: Int) {
        val track = s.track ?: return
        try {
            dir.mkdirs()
            val art = s.art?.let { b ->
                val name = "$ART$track$PNG"
                if (put(name) { png(b, it) }) name else null
            }
            if (put(STATE) { it.write(text(CoverSnap(track, s.title, s.artist, side, art)).toByteArray()); true }) {
                dir.listFiles()?.filter { it.name.startsWith(ART) && it.name.endsWith(PNG) && it.name != art }?.forEach { it.delete() }
            } else {
                log("cover snapshot not kept", null)
            }
        } catch (e: IOException) {
            log("cover snapshot not kept", e)
        }
    }

    fun sweep() {
        dir.listFiles()?.filter { it.name.endsWith(TMP) }?.forEach { it.delete() }
    }

    private fun put(name: String, body: (FileOutputStream) -> Boolean): Boolean {
        val tmp = File.createTempFile(name, TMP, dir)
        val wrote = FileOutputStream(tmp).use {
            val ok = body(it)
            it.fd.sync()
            ok
        }
        val moved = wrote && tmp.renameTo(File(dir, name))
        if (!moved) tmp.delete()
        return moved
    }

    companion object {
        private const val STATE = "state"
        private const val ART = "art-"
        private const val PNG = ".png"
        private const val TMP = ".tmp"
        private const val FIELDS = 5

        fun text(s: CoverSnap): String =
            listOf(s.track.toString(), line(s.title), line(s.artist), s.side.toString(), s.art.orEmpty()).joinToString("\n", postfix = "\n")

        fun parse(text: String): CoverSnap? {
            val p = text.split('\n')
            if (p.size != FIELDS + 1 || p.last().isNotEmpty()) return null
            val (track, title, artist, side, art) = p
            return CoverSnap(track.toLongOrNull() ?: return null, title, artist, side.toIntOrNull() ?: return null, art.ifEmpty { null })
        }

        private fun line(s: String) = s.replace('\n', ' ').replace('\r', ' ')

        private fun decodePng(f: File): Bitmap? =
            BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 })
    }
}
