package net.seilent.funeplayer.widget

import android.view.Display
import org.junit.Assert.assertEquals
import org.junit.Test

class CoverSizeTest {
    private val f2 = 352f to 339f

    @Test
    fun theSizesListComesFirstAndThePortraitPairSecond() {
        assertEquals(f2, CoverSize.dp(listOf(f2, 400f to 400f), 100, 100))
        assertEquals(f2, CoverSize.dp(null, 352, 339))
        assertEquals(f2, CoverSize.dp(emptyList(), 352, 339))
        assertEquals(836 to 805, CoverSize.px(f2, 2.375f))
        assertEquals(null, CoverSize.px(0f to 0f, 2.375f))
    }

    @Test
    fun theCoverIsThePresentationDisplayThatIsTrustedAndShowsDecorations() {
        val f12 = 2 or 8 or 64 or 128
        assertEquals(1, CoverSize.cover(listOf(0 to 0, 1 to f12)))
        assertEquals(Display.DEFAULT_DISPLAY, CoverSize.cover(listOf(0 to 0, 3 to (2 or 8))))
        assertEquals(Display.DEFAULT_DISPLAY, CoverSize.cover(listOf(0 to 0, 3 to (8 or 128))))
        assertEquals(Display.DEFAULT_DISPLAY, CoverSize.cover(listOf(0 to f12)))
        assertEquals(4, CoverSize.cover(listOf(0 to 0, 3 to (8 or 64), 4 to f12)))
    }
}
