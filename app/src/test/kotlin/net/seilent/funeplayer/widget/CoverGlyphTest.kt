package net.seilent.funeplayer.widget

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import net.seilent.funekit.gen.Glyph
import net.seilent.funekit.gen.Glyphs
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.glyph
import net.seilent.funekit.kit.ring
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import net.seilent.funeplayer.ui.R as UiR

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class CoverGlyphTest {
    private val context = RuntimeEnvironment.getApplication()

    private class Coverage(val alpha: IntArray, val px: Int) {
        val area: Double get() = alpha.sumOf { it.toDouble() } / 255.0

        fun box(): List<Int> {
            var x0 = px
            var y0 = px
            var x1 = 0
            var y1 = 0
            for (y in 0 until px) for (x in 0 until px) if (alpha[y * px + x] >= 128) {
                x0 = minOf(x0, x)
                y0 = minOf(y0, y)
                x1 = maxOf(x1, x + 1)
                y1 = maxOf(y1, y + 1)
            }
            return listOf(x0, y0, x1, y1)
        }
    }

    private fun kit(px: Int, draw: DrawScope.(Offset) -> Unit): Coverage {
        val img = ImageBitmap(px, px)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(img), Size(px.toFloat(), px.toFloat())) {
            draw(Offset(px / 2f, px / 2f))
        }
        val argb = IntArray(px * px)
        img.readPixels(argb)
        return Coverage(IntArray(px * px) { argb[it] ushr 24 }, px)
    }

    private fun vector(id: Int, px: Int): Coverage {
        val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val d = context.getDrawable(id)!!
        d.setBounds(0, 0, px, px)
        d.draw(android.graphics.Canvas(b))
        val argb = IntArray(px * px)
        b.getPixels(argb, 0, px, 0, 0, px, px)
        return Coverage(IntArray(px * px) { argb[it] ushr 24 }, px)
    }

    private fun near(a: List<Int>, b: List<Int>, what: String) {
        for (i in a.indices) assertTrue("$what ink box $a against $b", abs(a[i] - b[i]) <= 1)
    }

    @Test
    fun eachGlyphDrawableDrawsAsTheKitGlyphAtTheCoverSlot() {
        val slot = CoverLayout.of(948, 1048).glyph
        assertEquals(48, slot)
        val rows = listOf<Pair<Glyph, Int>>(
            Glyphs.play to UiR.drawable.fp_glyph_play,
            Glyphs.pause to UiR.drawable.fp_glyph_pause,
            Glyphs.next to UiR.drawable.fp_glyph_next,
            Glyphs.previous to UiR.drawable.fp_glyph_previous,
        )
        for ((g, id) in rows) {
            val k = kit(slot) { glyph(g, it, slot.toFloat(), Ink.white, Tok.alpha_full) }
            val v = vector(id, slot)
            near(v.box(), k.box(), g.name)
            assertTrue("${g.name} area ${v.area} against ${k.area}", abs(v.area / k.area - 1.0) <= 0.02)
        }
    }

    @Test
    fun theRingDrawableDrawsAsTheKitRingWithItsUnroundedStroke() {
        val cases = listOf(Triple(836, 805, 6.31 / 6.0), Triple(948, 1048, 8.17 / 8.0))
        for ((w, h, stroke) in cases) {
            val l = CoverLayout.of(w, h)
            val k = kit(l.ringD) { ring(it, l.ringD.toFloat(), l.ringStroke.toFloat(), Ink.white, Tok.alpha_full) }
            val v = vector(UiR.drawable.fp_ring, l.ringD)
            near(v.box(), k.box(), "ring at $w x $h")
            val ratio = v.area / k.area
            assertTrue("ring at $w x $h area ratio $ratio against the stroke ratio $stroke", abs(ratio / stroke - 1.0) <= 0.02)
        }
    }
}
