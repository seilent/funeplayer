package net.seilent.funeplayer.engine

import java.io.File
import java.io.IOException

object BootId {
    const val PATH = "/proc/sys/kernel/random/boot_id"

    private val ID = Regex("[0-9a-f-]+")
    private const val NONE = "-"
    private const val TEXT_SHOWN = 64

    fun read(file: File, log: (String) -> Unit): String? {
        val text = try {
            file.readText().trim()
        } catch (e: IOException) {
            log("boot id unreadable: ${e.message}")
            return null
        }
        if (text == NONE || !ID.matches(text)) {
            log("boot id unreadable: \"${text.take(TEXT_SHOWN)}\"")
            return null
        }
        log("boot id $text")
        return text
    }
}
