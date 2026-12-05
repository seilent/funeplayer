package net.seilent.funeplayer.launcher

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import net.seilent.funeplayer.FuneApp
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

private const val TAG = "fp-prefs"
private const val FILE = "prefs"
private const val TMP = ".tmp"
private const val LYRICS_MODE = "lyricsMode"
private const val ON = "on"

class Prefs(
    private val file: File,
    private val open: (File) -> FileInputStream = ::FileInputStream,
    private val create: (File) -> FileOutputStream = ::FileOutputStream,
    private val log: (String) -> Unit = { Log.w(TAG, it) },
) {
    private var readFailed = false
    private var lines: List<String> = read()
    private val state = MutableStateFlow(parse(lines))
    private val writes = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    val values: StateFlow<Map<String, String>> = state.asStateFlow()

    val unread: Boolean get() = readFailed

    val lyricsMode: Boolean get() = values.value[LYRICS_MODE] == ON

    fun setLyricsMode(on: Boolean): Job = write(mapOf(LYRICS_MODE to if (on) ON else null))

    @Synchronized
    fun write(change: Map<String, String?>): Job {
        var next = lines
        for ((key, value) in change) next = edit(next, key, value)
        lines = next
        state.value = parse(next)
        return writes.launch { if (readFailed) log("prefs: ${file.name} not read, write dropped") else save(next) }
    }

    @Synchronized
    fun update(edit: (Map<String, String>) -> Map<String, String?>): Job? = edit(state.value).takeIf { it.isNotEmpty() }?.let(::write)

    fun update(key: String, edit: (String?) -> String?): Job? = update { v -> mapOf(key to edit(v[key])) }

    private fun read(): List<String> {
        if (!file.isFile) return emptyList()
        return try {
            open(file).bufferedReader().use { it.readLines() }
        } catch (e: IOException) {
            log("prefs: ${e.message}")
            readFailed = true
            emptyList()
        }
    }

    private fun save(text: List<String>) {
        val dir = file.parentFile ?: return
        val tmp = try {
            File.createTempFile(FILE, TMP, dir)
        } catch (e: IOException) {
            log("prefs: ${e.message}")
            return
        }
        try {
            create(tmp).use {
                it.write(text.joinToString("") { l -> "$l\n" }.toByteArray())
                it.fd.sync()
            }
            if (!tmp.renameTo(file)) {
                tmp.delete()
                log("prefs: ${file.name} not replaced")
            }
        } catch (e: IOException) {
            tmp.delete()
            log("prefs: ${e.message}")
        }
    }

    companion object {
        fun of(context: Context): Prefs = (context.applicationContext as FuneApp).prefs

        fun at(context: Context): Prefs = Prefs(File(context.filesDir, FILE))

        private fun keyOf(line: String): String? = line.indexOf('=').takeIf { it >= 0 }?.let { line.substring(0, it) }

        private fun parse(lines: List<String>): Map<String, String> =
            lines.mapNotNull { l -> keyOf(l)?.let { k -> k to l.substring(k.length + 1) } }.toMap()

        private fun edit(lines: List<String>, key: String, value: String?): List<String> {
            val at = lines.indexOfFirst { keyOf(it) == key }
            val kept = lines.filterIndexed { i, l -> i == at || keyOf(l) != key }
            if (value == null) return kept.filter { keyOf(it) != key }
            if (at < 0) return kept + "$key=$value"
            return kept.map { if (keyOf(it) == key) "$key=$value" else it }
        }
    }
}
