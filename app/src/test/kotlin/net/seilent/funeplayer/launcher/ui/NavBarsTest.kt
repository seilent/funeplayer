package net.seilent.funeplayer.launcher.ui

import net.seilent.funekit.Nav
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavBarsTest {
    @Test
    fun aHiddenButtonsBarLaysOutAsNoneAndEveryOtherModeStays() {
        assertEquals(Nav.None, laidNav(Nav.Buttons, true))
        assertEquals(Nav.Gesture, laidNav(Nav.Gesture, true))
        assertEquals(Nav.None, laidNav(Nav.None, true))
        for (n in Nav.entries) assertEquals(n, laidNav(n, false))
    }

    @Test
    fun aStoredOffHidesNothingOffA3ButtonWindow() {
        assertFalse("a 3 button window takes the stored off", rowOn(row = false, raw = Nav.Buttons))
        assertTrue("a gesture window keeps its handle", rowOn(row = false, raw = Nav.Gesture))
        assertTrue("a window with no bar hides nothing", rowOn(row = false, raw = Nav.None))
        for (n in Nav.entries) assertTrue("the row on stays on for $n", rowOn(row = true, raw = n))
    }

    @Test
    fun theRowOffHidesTheBarOutsideMultiWindowOnly() {
        assertTrue(navHidden(row = false, inMultiWindow = false))
        assertFalse(navHidden(row = false, inMultiWindow = true))
        assertFalse(navHidden(row = true, inMultiWindow = false))
        assertFalse(navHidden(row = true, inMultiWindow = true))
    }
}
