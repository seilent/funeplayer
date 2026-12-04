package net.seilent.funeplayer.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CoverDensityTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun file(dir: File) = File(dir, "density")

    @Test
    fun aFoundDensityIsTakenAndWrittenOnce() {
        val dir = tmp.newFolder()
        val d = CoverDensity(dir)
        val first = d.pick(COVER, MAIN)
        assertEquals(COVER, first.density)
        assertTrue(first.changed)
        val written = file(dir).lastModified()
        file(dir).setLastModified(written - AGO)
        val again = d.pick(COVER, MAIN)
        assertFalse(again.changed)
        assertEquals(written - AGO, file(dir).lastModified())
    }

    @Test
    fun withNoFoundDensityTheKeptOneHoldsAndANewInstanceReadsItBack() {
        val dir = tmp.newFolder()
        CoverDensity(dir).pick(COVER, MAIN)
        val d = CoverDensity(dir)
        assertEquals(COVER, d.last)
        val p = d.pick(null, MAIN)
        assertEquals(COVER, p.density)
        assertFalse(p.changed)
    }

    @Test
    fun withNeitherTheFallbackIsTaken() {
        val p = CoverDensity(tmp.newFolder()).pick(null, MAIN)
        assertEquals(MAIN, p.density)
        assertFalse(p.changed)
    }

    @Test
    fun aNewFoundDensityAnswersChanged() {
        val d = CoverDensity(tmp.newFolder())
        d.pick(COVER, MAIN)
        assertTrue(d.pick(OTHER, MAIN).changed)
        assertEquals(OTHER, d.last)
    }

    @Test
    fun anAbsentAndAnUnparsableFileReadAsNone() {
        assertNull(CoverDensity(tmp.newFolder()).last)
        val dir = tmp.newFolder()
        file(dir).writeText("not a density\n")
        assertNull(CoverDensity(dir).last)
    }

    @Test
    fun overAReadOnlyDirANewDensityAnswersChangedOnceAndMovesLast() {
        val dir = tmp.newFolder()
        assertTrue(dir.setWritable(false))
        try {
            val logs = ArrayList<String>()
            val d = CoverDensity(dir) { m, _ -> logs += m }
            assertTrue(d.pick(COVER, MAIN).changed)
            assertFalse(d.pick(COVER, MAIN).changed)
            assertEquals(COVER, d.last)
            assertEquals(1, logs.size)
        } finally {
            dir.setWritable(true)
        }
    }

    private companion object {
        const val COVER = 2.375f
        const val OTHER = 2.5f
        const val MAIN = 2.625f
        const val AGO = 60_000L
    }
}
