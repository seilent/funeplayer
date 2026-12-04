package net.seilent.funeplayer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowBarsTest {
    @Test
    fun theBarShowsWithTheRowOnAndNoScene() {
        val b = WindowBars()
        assertTrue("a new window shows the bar", b.shown)
        b.take(Bars(row = true, scene = true))
        assertFalse("a scene hides the bar with the row on", b.shown)
        b.take(Bars(row = false, scene = false))
        assertFalse("the row off hides the bar", b.shown)
        b.take(Bars(row = false, scene = true))
        assertFalse("the row off and a scene hide the bar", b.shown)
        b.take(Bars(row = true, scene = false))
        assertTrue("the row on with no scene shows the bar", b.shown)
    }

    @Test
    fun theActivitysLandClearsTheScene() {
        val b = WindowBars()
        b.take(Bars(row = true, scene = true))
        assertFalse("premise: the scene hides the bar", b.shown)
        b.landed()
        assertTrue("the land clears the scene", b.shown)
        b.take(Bars(row = false, scene = true))
        b.landed()
        assertFalse("the land keeps the row", b.shown)
    }

    @Test
    fun aReportAsksForTheBarsUnlessTheImeRoseAlone() {
        val b = WindowBars()
        assertTrue("a report with no IME asks for the bars", b.take(Bars(row = false, scene = false)))
        assertFalse("the IME's rise asks nothing", b.take(Bars(row = false, scene = false, ime = true)))
        assertTrue("the IME's fall asks for the bars again", b.take(Bars(row = false, scene = false)))
        assertFalse("the bar the row hides is hidden at the fall", b.shown)
        b.take(Bars(row = false, scene = false, ime = true))
        assertTrue("a scene under the IME still asks", b.take(Bars(row = false, scene = true, ime = true)))
        assertTrue("a row change under the IME still asks", b.take(Bars(row = true, scene = true, ime = true)))
    }
}
