package net.seilent.funeplayer

import android.graphics.Matrix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class WindowCarryTest {
    @Test
    fun aWindowPointMapsByThePageMatrixInPageSpace() {
        val m = Matrix().apply {
            setScale(SCALE, SCALE, PIVOT_X, PIVOT_Y)
            postTranslate(SHIFT_X, SHIFT_Y)
        }
        val page = floatArrayOf(X, Y)
        m.mapPoints(page)
        val window = floatArrayOf(X + LEFT, Y)
        requireNotNull(windowCarry(LEFT.toInt(), m)).mapPoints(window)
        assertEquals(page[0] + LEFT, window[0], EPS)
        assertEquals(page[1], window[1], EPS)
        assertNull(windowCarry(LEFT.toInt(), null))
    }

    companion object {
        private const val LEFT = 320f
        private const val SCALE = 2f
        private const val PIVOT_X = 10f
        private const val PIVOT_Y = 20f
        private const val SHIFT_X = 5f
        private const val SHIFT_Y = 7f
        private const val X = 100f
        private const val Y = 50f
        private const val EPS = 1e-3f
    }
}
