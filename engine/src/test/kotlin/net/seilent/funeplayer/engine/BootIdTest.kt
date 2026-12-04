package net.seilent.funeplayer.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BootIdTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val lines = mutableListOf<String>()

    @Test
    fun anIdIsReadAndLogged() {
        val f = tmp.newFile().apply { writeText("$ID\n") }
        assertEquals(ID, BootId.read(f) { lines += it })
        assertEquals(listOf("boot id $ID"), lines)
    }

    @Test
    fun aMissingFileIsNoIdAndLogs() {
        assertNull(BootId.read(File(tmp.root, "none")) { lines += it })
        assertEquals(1, lines.size)
        assertEquals("boot id unreadable", lines[0].substringBefore(':'))
    }

    @Test
    fun aTextThatIsNoIdIsNoId() {
        for (text in listOf("", "-", "a b", "NOT-AN-ID")) {
            lines.clear()
            val f = tmp.newFile().apply { writeText(text) }
            assertNull(text, BootId.read(f) { lines += it })
            assertEquals(text, "boot id unreadable", lines.single().substringBefore(':'))
        }
    }

    private companion object {
        const val ID = "6f2c1d3a-9b8e-4c7d-a1f0-2e3d4c5b6a79"
    }
}
