package net.seilent.funeplayer.launcher.ui

import net.seilent.funekit.Dpi
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Window
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ScaleKeyTest {
    private val none = Insets(0, 0, 0, 0)
    private val dpi = Dpi(403.411f, 403.411f, 440, 1080, 2160, 1, 1080, 2160)

    private fun window(ime: Int, nav: Int = 132, gestures: Insets = none, cutout: Insets = none) =
        Window(1080, 2160, 34, Insets(0, 72, 0, 0), Insets(0, 0, 0, nav), gestures, cutout, Insets(0, 0, 0, ime), dpi)

    private fun bars(bottom: Int = 132) = Insets(0, 72, 0, bottom)

    private fun key(w: Window, b: Insets = bars()) = pageScaleKey(w, Nav.Buttons, b, 392, 785, dpi)

    @Test
    fun anImeInsetLeavesThePageScaleKey() {
        assertEquals(key(window(0)), key(window(800)))
    }

    @Test
    fun aNavigationBarChangeMovesTheKey() {
        assertNotEquals(key(window(0)), key(window(0, 96)))
    }

    @Test
    fun aGestureInsetOrACutoutTopMovesTheKey() {
        assertNotEquals(key(window(0)), key(window(0, gestures = Insets(82, 0, 0, 0))))
        assertNotEquals(key(window(0)), key(window(0, gestures = Insets(0, 0, 82, 0))))
        assertNotEquals(key(window(0)), key(window(0, cutout = Insets(0, 80, 0, 0))))
    }

    @Test
    fun theBarsIgnoringVisibilityMoveTheKeyByValue() {
        assertEquals("equal bars give one key", key(window(0), bars()), key(window(0), bars()))
        assertNotEquals("a bar change moves the key", key(window(0), bars()), key(window(0), bars(96)))
    }
}
