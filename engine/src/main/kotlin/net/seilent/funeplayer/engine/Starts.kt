package net.seilent.funeplayer.engine

import java.io.File
import java.io.IOException
import kotlin.random.Random

class Starts(private val dir: File, private val log: (String) -> Unit, private val random: () -> Int = { Random.nextInt() }) {
    class Start(val id: Long, val safe: Boolean)

    private var counter = 0L
    private val store = SyncedFile(dir, FILE)

    fun next(): Start {
        store.sweep()
        val file = store.file
        val text = try {
            if (file.exists()) file.readText() else null
        } catch (e: IOException) {
            return fallback("$FILE unreadable: ${e.message}")
        }
        val read = if (text == null) 0L to 0L else parse(text) ?: return fallback("$FILE not parsed: \"${text.take(TEXT_SHOWN)}\"")
        counter = read.first + 1
        if (!store.write("$counter ${read.second + 1}")) return fallback("$FILE not written")
        val safe = read.second >= SAFE_AFTER
        if (safe) setAside()
        return Start(counter, safe)
    }

    fun opened() {
        if (store.write("$counter 0") || store.write("$counter 0")) return
        log("$FILE open mark not cleared")
    }

    private fun parse(text: String): Pair<Long, Long>? {
        val parts = text.trim().split(Regex("\\s+"))
        val n = parts.getOrNull(0)?.toLongOrNull() ?: return null
        if (parts.size == 1) return n to 0L
        val marks = parts[1].toLongOrNull() ?: return null
        return if (parts.size == 2) n to marks else null
    }

    private fun fallback(why: String): Start {
        val id = FALLBACK or (random().toLong() and LOW)
        log("$why, start $id")
        return Start(id, false)
    }

    private fun setAside() {
        val core = File(dir, JniNative.CORE)
        val kept = QUEUE.any { File(core, "$it$SAFE").exists() }
        val to = if (kept) "$SAFE$LAST" else SAFE
        val older = mutableListOf<String>()
        for (name in QUEUE) {
            val from = File(core, name)
            val target = File(core, "$name$to")
            if (!from.exists()) {
                if (target.exists()) older += target.name
                continue
            }
            if (from.renameTo(target)) log("safe start $counter: $name to ${target.name}") else log("safe start $counter: $name not moved")
        }
        if (older.isNotEmpty()) log("safe start $counter: ${older.joinToString(", ")} from an earlier start")
    }

    private companion object {
        const val FILE = "player-starts"
        const val SAFE_AFTER = 2L
        const val TEXT_SHOWN = 64
        const val FALLBACK = 0x40000000L
        const val LOW = 0x3fffffffL
        const val SAFE = ".safe"
        const val LAST = ".last"
        val QUEUE = listOf("queue.bin", "queue.ids", "state.json")
    }
}
