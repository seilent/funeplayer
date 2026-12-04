package net.seilent.funeplayer.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StartsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val lines = mutableListOf<String>()

    private fun starts(dir: File) = Starts(dir, { lines += it }, { RANDOM })

    private fun core(dir: File) = File(dir, JniNative.CORE).apply { mkdirs() }

    private fun marks(dir: File) = File(dir, FILE).readText()

    @Test
    fun anOldOneNumberFileReadsAsNoMark() {
        val dir = tmp.newFolder()
        File(dir, FILE).writeText("7")
        val s = starts(dir).next()
        assertEquals(8L, s.id)
        assertFalse(s.safe)
        assertEquals("8 1", marks(dir))
    }

    @Test
    fun nextSetsTheMarkAndOpenedClearsIt() {
        val dir = tmp.newFolder()
        val st = starts(dir)
        assertEquals(1L, st.next().id)
        assertEquals("1 1", marks(dir))
        st.opened()
        assertEquals("1 0", marks(dir))
    }

    @Test
    fun twoStartsThatDiedWhileOpeningMakeTheThirdSafe() {
        val dir = tmp.newFolder()
        assertFalse(starts(dir).next().safe)
        assertFalse(starts(dir).next().safe)
        val third = starts(dir).next()
        assertTrue(third.safe)
        assertEquals(3L, third.id)
    }

    @Test
    fun aStartWhoseOpenReturnedResetsTheCount() {
        val dir = tmp.newFolder()
        starts(dir).next()
        val st = starts(dir)
        st.next()
        st.opened()
        val after = starts(dir).next()
        assertFalse(after.safe)
        assertFalse(starts(dir).next().safe)
    }

    @Test
    fun aSafeStartSetsTheQueueAsideAndAnotherGoesToSafeLast() {
        val dir = tmp.newFolder()
        val core = core(dir)
        for (n in QUEUE) File(core, n).writeText("first $n")
        File(dir, FILE).writeText("4 2")
        assertTrue(starts(dir).next().safe)
        for (n in QUEUE) {
            assertFalse(File(core, n).exists())
            assertEquals("first $n", File(core, "$n.safe").readText())
        }
        for (n in QUEUE) File(core, n).writeText("second $n")
        assertTrue(starts(dir).next().safe)
        for (n in QUEUE) {
            assertEquals("first $n", File(core, "$n.safe").readText())
            assertEquals("second $n", File(core, "$n.safe.last").readText())
            assertFalse(File(core, n).exists())
        }
    }

    @Test
    fun aPartialTrioMovesWhatExistsAndKeepsTheOlderSafeLast() {
        val dir = tmp.newFolder()
        val core = core(dir)
        for (n in QUEUE) File(core, "$n.safe").writeText("safe $n")
        for (n in QUEUE) File(core, "$n.safe.last").writeText("older $n")
        File(core, "queue.bin").writeText("now queue.bin")
        File(core, "state.json").writeText("now state.json")
        File(dir, FILE).writeText("9 3")
        assertTrue(starts(dir).next().safe)
        assertEquals("now queue.bin", File(core, "queue.bin.safe.last").readText())
        assertEquals("now state.json", File(core, "state.json.safe.last").readText())
        assertEquals("older queue.ids", File(core, "queue.ids.safe.last").readText())
        assertTrue(lines.any { "queue.ids.safe.last" in it && "earlier start" in it })
        assertTrue(lines.any { "start 10" in it && "queue.bin" in it })
    }

    @Test
    fun aFileThatDoesNotParseIsLoggedWithItsText() {
        val dir = tmp.newFolder()
        File(dir, FILE).writeText("7 x")
        val s = starts(dir).next()
        assertEquals(0x40000000L or (RANDOM.toLong() and 0x3fffffffL), s.id)
        assertFalse(s.safe)
        assertTrue(lines.any { "not parsed" in it && "\"7 x\"" in it })
    }

    @Test
    fun aWriteThatFailsGivesAStartWithBit30SetAndNoThrow() {
        val dir = tmp.newFolder()
        assertTrue(dir.setWritable(false))
        try {
            val st = starts(dir)
            val s = st.next()
            st.opened()
            assertEquals(0x40000000L or (RANDOM.toLong() and 0x3fffffffL), s.id)
            assertFalse(s.safe)
            assertTrue(lines.isNotEmpty())
        } finally {
            dir.setWritable(true)
        }
    }

    @Test
    fun aStartRemovesTheTempFilesOfItsOwnWritesOnly() {
        val dir = tmp.newFolder()
        val own = File(dir, "${FILE}4021.tmp").apply { writeText("3 1") }
        val other = File(dir, "player-sleep77.tmp").apply { writeText("- 0") }
        starts(dir).next()
        assertFalse("a temp file a death left between its create and its rename goes", own.exists())
        assertTrue("another store's temp file stays", other.exists())
        assertEquals("1 1", marks(dir))
    }

    private companion object {
        const val FILE = "player-starts"
        const val RANDOM = 0x12345678
        val QUEUE = listOf("queue.bin", "queue.ids", "state.json")
    }
}
