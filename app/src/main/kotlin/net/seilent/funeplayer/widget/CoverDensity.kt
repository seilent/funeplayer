package net.seilent.funeplayer.widget

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

class CoverDensity(private val dir: File, private val log: (String, Throwable?) -> Unit = { _, _ -> }) {
    class Pick(val density: Float, val changed: Boolean)

    var last: Float? = read()
        private set

    fun pick(found: Float?, fallback: Float): Pick {
        if (found == null) return Pick(last ?: fallback, false)
        if (found == last) return Pick(found, false)
        last = found
        write(found)
        return Pick(found, true)
    }

    private fun read(): Float? = try {
        File(dir, NAME).takeIf { it.isFile }?.readText()?.trim()?.toFloatOrNull()?.takeIf { it > 0f }
    } catch (e: IOException) {
        null
    }

    private fun write(d: Float) {
        try {
            dir.mkdirs()
            val tmp = File.createTempFile(NAME, TMP, dir)
            FileOutputStream(tmp).use {
                it.write("$d\n".toByteArray())
                it.fd.sync()
            }
            if (!tmp.renameTo(File(dir, NAME))) {
                tmp.delete()
                log("cover density not kept", null)
            }
        } catch (e: IOException) {
            log("cover density not kept", e)
        }
    }

    private companion object {
        const val NAME = "density"
        const val TMP = ".tmp"
    }
}
