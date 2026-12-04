package net.seilent.funeplayer.launcher

import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.atomic.AtomicInteger

class PrefsTest {
    @get:Rule
    val dir = TemporaryFolder()

    private val logs: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val file get() = File(dir.root, "prefs")

    private fun prefs(open: (File) -> FileInputStream = ::FileInputStream, create: (File) -> FileOutputStream = ::FileOutputStream) =
        Prefs(file, open, create) { logs += it }

    private fun Job.done() = runBlocking { withTimeout(WAIT_MS) { join() } }

    private fun stored(): String = file.readText()

    private fun torn(f: File) = object : FileOutputStream(f) {
        override fun write(b: ByteArray) {
            super.write(b, 0, b.size / 2)
            throw IOException("torn")
        }
    }

    @Test
    fun aStoredFileIsInTheFirstValue() {
        file.writeText("lyricsMode=on\nclock=12h\n")
        val p = prefs()
        assertEquals(mapOf("lyricsMode" to "on", "clock" to "12h"), p.values.value)
        assertTrue(p.lyricsMode)
    }

    @Test
    fun aFileThatFailsToReadLogsAndStartsWithNoLines() {
        file.writeText("lyricsMode=on\n")
        val p = prefs(open = { throw IOException("held") })
        assertEquals(emptyMap<String, String>(), p.values.value)
        assertFalse(p.lyricsMode)
        assertEquals(listOf("prefs: held"), logs.toList())
    }

    @Test
    fun aFileThatFailedToReadIsNeverReplaced() {
        val held: (File) -> FileInputStream = { throw IOException("held") }
        prefs(open = held).write(mapOf("clock" to "12h")).done()
        assertEquals("premise: a missing file is no failure", "clock=12h\n", stored())
        file.writeText("accentOff=off\nlyricsMode=on\n")
        val p = prefs(open = held)
        p.write(mapOf("clock" to "12h")).done()
        assertEquals(mapOf("clock" to "12h"), p.values.value)
        assertEquals("accentOff=off\nlyricsMode=on\n", stored())
        assertEquals(listOf("prefs: held", "prefs: prefs not read, write dropped"), logs.toList())
    }

    @Test
    fun aWriteIsInTheValuesBeforeTheFileLands() {
        val go = CountDownLatch(1)
        val p = prefs(create = {
            go.await(WAIT_MS, MILLISECONDS)
            FileOutputStream(it)
        })
        val j = p.write(mapOf("clock" to "12h"))
        assertEquals("12h", p.values.value["clock"])
        assertFalse("premise: the file write is held", file.exists())
        go.countDown()
        j.done()
        assertEquals("clock=12h\n", stored())
    }

    @Test
    fun twoKeysWrittenInOneFrameBothStay() {
        val p = prefs()
        p.write(mapOf("clock" to "12h"))
        val j = p.write(mapOf("lyricsMode" to "on"))
        assertEquals(mapOf("clock" to "12h", "lyricsMode" to "on"), p.values.value)
        j.done()
        assertEquals("clock=12h\nlyricsMode=on\n", stored())
    }

    @Test
    fun unknownLinesSurviveARewrite() {
        file.writeText("later=7\nlyricsMode=on\nclock=off\n")
        val p = prefs()
        p.setLyricsMode(false).done()
        assertEquals("later=7\nclock=off\n", stored())
        assertEquals(mapOf("later" to "7", "clock" to "off"), p.values.value)
    }

    @Test
    fun aLineWithNoEqualsIsKeptAndReadAsNothing() {
        file.writeText("kept\nclock=off\n")
        val p = prefs()
        assertEquals(mapOf("clock" to "off"), p.values.value)
        p.write(mapOf("clock" to "12h")).done()
        assertEquals("kept\nclock=12h\n", stored())
    }

    @Test
    fun lyricsModeIsWrittenOnlyWhenOn() {
        val p = prefs()
        p.setLyricsMode(true).done()
        assertEquals("lyricsMode=on\n", stored())
        assertTrue(p.lyricsMode)
        p.setLyricsMode(false).done()
        assertEquals("", stored())
        assertFalse(p.lyricsMode)
    }

    @Test
    fun aLyricsModeOtherThanOnReadsOff() {
        file.writeText("lyricsMode=yes\n")
        val p = prefs()
        assertEquals("premise: the line reads", "yes", p.values.value["lyricsMode"])
        assertFalse(p.lyricsMode)
    }

    @Test
    fun aWriteThatFailsMidStreamLeavesTheLastFile() {
        file.writeText("clock=off\n")
        val p = prefs(create = ::torn)
        p.write(mapOf("clock" to "12h", "lyricsMode" to "on")).done()
        assertEquals("clock=off\n", stored())
        assertEquals("no temp file is left", listOf(file.name), dir.root.list()!!.toList())
        assertEquals(listOf("prefs: torn"), logs.toList())
        assertEquals("the value stays for this run", "12h", p.values.value["clock"])
    }

    @Test
    fun aSlowFirstWriteIsFollowedByTheLast() {
        val held = CountDownLatch(1)
        val second = CountDownLatch(1)
        val opens = AtomicInteger()
        val p = prefs(create = {
            if (opens.incrementAndGet() == 1) held.await(WAIT_MS, MILLISECONDS) else second.countDown()
            FileOutputStream(it)
        })
        val a = p.write(mapOf("clock" to "12h"))
        val b = p.write(mapOf("clock" to "off"))
        assertFalse("the last waits for the first", second.await(QUEUED_MS, MILLISECONDS))
        held.countDown()
        a.done()
        b.done()
        assertEquals("clock=off\n", stored())
    }

    companion object {
        const val WAIT_MS = 5_000L
        const val QUEUED_MS = 300L
    }
}
