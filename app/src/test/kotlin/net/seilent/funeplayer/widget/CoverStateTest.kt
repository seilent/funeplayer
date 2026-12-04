package net.seilent.funeplayer.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CoverStateTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun store(dir: File) = CoverStore(dir, { _, out -> out.write(byteArrayOf(1)); true }, { null })

    @Test
    fun aWriteAndASweepLeaveTheKeptDensity() {
        val dir = tmp.newFolder()
        File(dir, "density").writeText("2.375\n")
        File(dir, "x.tmp").writeText("")
        val s = store(dir)
        s.sweep()
        assertTrue(s.write(CoverState(7, "Slow Comet", "Amber Field", true, null), 300))
        assertEquals("2.375\n", File(dir, "density").readText())
        assertEquals(false, File(dir, "x.tmp").exists())
    }

    @Test
    fun theSnapshotRoundTrips() {
        val dir = tmp.newFolder()
        assertTrue(store(dir).write(CoverState(7, "Slow\nComet", "Amber Field", true, null), 300))
        assertEquals("7\nSlow Comet\nAmber Field\n300\n\n", File(dir, "state").readText())
        val back = store(dir).read()
        assertEquals(CoverState(7, "Slow Comet", "Amber Field", false, null), back)
        val snap = CoverStore.parse(CoverStore.text(CoverSnap(9, "a", "b", 489, "art-9.png")))!!
        assertEquals(listOf("9", "a", "b", "489", "art-9.png"), listOf(snap.track.toString(), snap.title, snap.artist, snap.side.toString(), snap.art))
    }

    @Test
    fun aTornOrMissingFileReadsAsNothingQueued() {
        val dir = tmp.newFolder()
        assertEquals(CoverState.NONE, store(dir).read())
        File(dir, "state").writeText("7\nSlow Comet\n")
        assertEquals(CoverState.NONE, store(dir).read())
        File(dir, "state").writeText("x\na\nb\n300\n\n")
        assertEquals(CoverState.NONE, store(dir).read())
    }

    @Test
    fun aStateWhoseNamedPngIsMissingDrawsNoArt() {
        val dir = tmp.newFolder()
        File(dir, "state").writeText(CoverStore.text(CoverSnap(7, "a", "b", 300, "art-7.png")))
        val s = store(dir).read()
        assertEquals(7L, s.track)
        assertNull(s.art)
    }

    @Test
    fun aReadOnlyDirWritesNothingAndThrowsNothing() {
        val dir = tmp.newFolder()
        assertTrue(dir.setWritable(false))
        try {
            assertFalse(store(dir).write(CoverState(7, "a", "b", true, null), 300))
            assertFalse(File(dir, "state").exists())
        } finally {
            dir.setWritable(true)
        }
    }

    @Test
    fun nothingQueuedIsNeverWritten() {
        val dir = tmp.newFolder()
        assertFalse(store(dir).write(CoverState.NONE, 300))
        assertFalse(File(dir, "state").exists())
    }

    @Test
    fun theSweepDeletesTempFilesLeftByAKilledWrite() {
        val dir = tmp.newFolder()
        File(dir, "state123.tmp").writeText("x")
        File(dir, "art-7.png456.tmp").writeText("x")
        File(dir, "art-7.png").writeText("x")
        store(dir).sweep()
        assertEquals(listOf("art-7.png"), dir.list()!!.toList())
    }
}
