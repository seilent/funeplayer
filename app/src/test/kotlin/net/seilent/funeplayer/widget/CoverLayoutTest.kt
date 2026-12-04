package net.seilent.funeplayer.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverLayoutTest {
    private class Want(
        val w: Int,
        val h: Int,
        val ppu: Float,
        val canvas: Int,
        val left: Int,
        val art: List<Int>,
        val artist: List<Int>,
        val title: List<Int>,
        val rings: List<Int>,
        val clip: List<Int>,
    )

    private val wants = listOf(
        Want(836, 805, 2.515625f, 604, 116, listOf(35, 299, 230), listOf(221, 60), listOf(628, 51), listOf(80, 302, 522, 734, 75, 6), listOf(36, 557)),
        Want(948, 1048, 3.275f, 786, 81, listOf(46, 389, 300), listOf(288, 78), listOf(818, 66), listOf(104, 393, 679, 956, 97, 8), listOf(47, 725)),
        Want(720, 748, 2.3375f, 561, 80, listOf(33, 277, 214), listOf(206, 56), listOf(584, 47), listOf(75, 280, 485, 682, 69, 6), listOf(33, 518)),
        Want(720, 960, 3f, 720, 0, listOf(42, 356, 275), listOf(264, 71), listOf(749, 61), listOf(96, 360, 622, 875, 89, 8), listOf(43, 665)),
    )

    @Test
    fun theCoverTakesTheNowPlayingPlacesAtItsOwnScale() {
        for (x in wants) {
            val l = CoverLayout.of(x.w, x.h)
            val at = "${x.w} x ${x.h}"
            assertEquals(at, x.ppu, l.s.stdPpu, 0.00001f)
            assertEquals(at, x.canvas, l.widthPx)
            assertEquals(at, x.left, l.left)
            assertEquals(at, x.art, listOf(l.art.x0, l.art.y0, l.art.w))
            assertEquals(at, l.art.w, l.art.h)
            assertEquals(at, x.artist, listOf(l.artist.baseline, l.artist.px))
            assertEquals(at, x.title, listOf(l.title.baseline, l.title.px))
            assertEquals(at, x.rings, listOf(l.ringCx(0), l.ringCx(1), l.ringCx(2), l.ringCy, l.ringD, l.ringStroke))
            assertEquals(at, x.clip, listOf(l.clip.x0, l.clip.x1))
            assertEquals(at, x.rings[4] / 2, l.glyph)
        }
    }

    @Test
    fun everyRectIsInsideTheWidget() {
        for (x in wants) {
            val l = CoverLayout.of(x.w, x.h)
            val rects = listOf(l.art) + (0 until l.rings).map { l.ring(it) }
            for (r in rects) {
                assertTrue("${x.w} x ${x.h}", l.left + r.x0 >= 0 && l.left + r.x1 <= x.w && r.y0 >= 0 && r.y1 <= x.h)
            }
            assertTrue(l.left + l.clip.x0 >= 0 && l.left + l.clip.x1 <= x.w)
            for (t in listOf(l.artist, l.title)) assertTrue(t.top >= 0 && t.baseline <= x.h)
            for (i in 0 until l.rings) {
                val g = l.glyphIn(i)
                assertTrue(g.x0 >= 0 && g.x1 <= l.ringD && g.y0 >= 0 && g.y1 <= l.ringD)
            }
        }
    }

    @Test
    fun theRingAndGlyphBoxesSitAboutTheRingCentreAsTheKitDrawsThem() {
        val l = CoverLayout.of(836, 805)
        val r = l.ring(1)
        assertEquals(listOf(302 - 37, 734 - 37, 302 + 38, 734 + 38), listOf(r.x0, r.y0, r.x1, r.y1))
        val g = l.glyphIn(1)
        assertEquals(listOf(37 - 18, 37 - 18, 37 + 19, 37 + 19), listOf(g.x0, g.y0, g.x1, g.y1))
    }
}
