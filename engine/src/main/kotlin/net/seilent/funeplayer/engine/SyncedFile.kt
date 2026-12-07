package net.seilent.funeplayer.engine

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

class SyncedFile(private val dir: File, override val name: String) : SleepStore {
    val file = File(dir, name)

    override fun read(): Result<String?> = try {
        Result.success(if (file.exists()) file.readText() else null)
    } catch (e: IOException) {
        Result.failure(e)
    }

    override fun write(text: String): Boolean = try {
        val tmp = File.createTempFile(name, null, dir)
        FileOutputStream(tmp).use {
            it.write(text.toByteArray())
            it.fd.sync()
        }
        val moved = tmp.renameTo(file)
        if (!moved) tmp.delete()
        moved
    } catch (e: IOException) {
        false
    }

    override fun sweep() {
        dir.listFiles { f -> f.name != name && f.name.startsWith(name) && f.name.endsWith(TMP) }?.forEach { it.delete() }
    }

    private companion object {
        const val TMP = ".tmp"
    }
}
