package net.seilent.funeplayer.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import net.seilent.funekit.Roles
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.np.NpRect
import net.seilent.funeplayer.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import net.seilent.funeplayer.ui.R as UiR

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class CoverViewsTest {
    private companion object {
        const val SLOT = 48
    }

    private val context = RuntimeEnvironment.getApplication()
    private val sizes = listOf(836 to 805, 948 to 1048)
    private val art = Bitmap.createBitmap(4, 4, Bitmap.Config.RGB_565)
    private val rings = listOf(R.id.cover_ring0, R.id.cover_ring1, R.id.cover_ring2)
    private val glyphs = listOf(R.id.cover_glyph0, R.id.cover_glyph1, R.id.cover_glyph2)

    private fun state(title: String = "Slow Comet", playing: Boolean = true, track: Long? = 7) =
        CoverState(track, title, "Amber Field", playing, art)

    private fun apply(s: CoverState, w: Int, h: Int, previous: Boolean = true): ViewGroup {
        val parent = FrameLayout(context)
        val v = CoverViews.build(context.packageName, s, w, h, previous).apply(context, parent)
        parent.addView(v)
        parent.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        parent.layout(0, 0, w, h)
        return v as ViewGroup
    }

    private fun bounds(v: View) = listOf(v.left, v.top, v.right, v.bottom)

    private fun rect(r: NpRect, dx: Int = 0) = listOf(r.x0 + dx, r.y0, r.x1 + dx, r.y1)

    private fun drawn(d: Drawable): Bitmap {
        val b = Bitmap.createBitmap(SLOT, SLOT, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, SLOT, SLOT)
        d.draw(Canvas(b))
        return b
    }

    private fun assertGlyph(id: Int, root: View, i: Int) =
        assertTrue("glyph $i", drawn(context.getDrawable(id)!!).sameAs(drawn(root.findViewById<ImageView>(glyphs[i]).drawable)))

    @Test
    fun theArtTheTextAndTheRingsSitWhereTheLayoutPutsThem() {
        for ((w, h) in sizes) {
            val l = CoverLayout.of(w, h)
            val root = apply(state(), w, h)
            assertEquals("$w x $h", rect(l.art, l.left), bounds(root.findViewById(R.id.cover_art)))
            for (i in 0 until l.rings) {
                assertEquals("$w x $h ring $i", rect(l.ring(i), l.left), bounds(root.findViewById(rings[i])))
                assertEquals("$w x $h glyph $i", rect(l.glyphIn(i)), bounds(root.findViewById(glyphs[i])))
            }
            for ((id, t) in listOf(R.id.cover_artist to l.artist, R.id.cover_title to l.title)) {
                val tv = root.findViewById<TextView>(id)
                assertEquals(l.left + l.clip.x0, tv.left)
                assertEquals(l.left + l.clip.x1, tv.right)
                assertEquals(t.px.toFloat(), tv.textSize, 0f)
                assertEquals(Tok.tracking * l.s.stdPpu / t.px, tv.letterSpacing, 0.00001f)
            }
        }
    }

    @Test
    fun eachLineSitsOnItsBaselineForLatinCjkAndRtlTitles() {
        for ((w, h) in sizes) {
            val l = CoverLayout.of(w, h)
            for (title in listOf("Slow Comet", "夜に駆ける", "שלום עולם")) {
                val root = apply(state(title), w, h)
                for ((id, t) in listOf(R.id.cover_artist to l.artist, R.id.cover_title to l.title)) {
                    val tv = root.findViewById<TextView>(id)
                    assertEquals("$w x $h $title", t.baseline, tv.top + tv.baseline)
                }
            }
        }
    }

    @Test
    fun theArtistIsCasedByItsRoleAndTheTitleKeptAsItIs() {
        val root = apply(state("Slow Comet"), 948, 1048)
        assertEquals("AMBER FIELD", root.findViewById<TextView>(R.id.cover_artist).text.toString())
        assertEquals("Slow Comet", root.findViewById<TextView>(R.id.cover_title).text.toString())
        assertEquals(Roles.npViewArtist.alpha, (root.findViewById<TextView>(R.id.cover_artist).currentTextColor ushr 24) / 255f, 0.002f)
    }

    @Test
    fun thePlayRingShowsPauseWhilePlayingAndPlayWhilePaused() {
        val playing = apply(state(playing = true), 948, 1048)
        assertGlyph(UiR.drawable.fp_glyph_previous, playing, 0)
        assertGlyph(UiR.drawable.fp_glyph_pause, playing, 1)
        assertGlyph(UiR.drawable.fp_glyph_next, playing, 2)
        assertGlyph(UiR.drawable.fp_glyph_play, apply(state(playing = false), 948, 1048), 1)
    }

    @Test
    fun withoutPreviousTheFirstRingIsGone() {
        val root = apply(state(), 836, 805, previous = false)
        assertEquals(View.GONE, root.findViewById<View>(rings[0]).visibility)
        assertEquals(View.VISIBLE, root.findViewById<View>(rings[1]).visibility)
        assertEquals(View.VISIBLE, apply(state(), 836, 805).findViewById<View>(rings[0]).visibility)
    }

    @Test
    fun nothingQueuedDrawsNoTextAndTheTileSlot() {
        val root = apply(CoverState.NONE, 948, 1048)
        assertEquals("", root.findViewById<TextView>(R.id.cover_artist).text.toString())
        assertEquals("", root.findViewById<TextView>(R.id.cover_title).text.toString())
        val a = root.findViewById<ImageView>(R.id.cover_art)
        assertNull(a.drawable)
        assertEquals(Tok.color_tile.toInt(), (a.background as ColorDrawable).color)
        assertEquals(Tok.color_bg.toInt(), (root.background as ColorDrawable).color)
        for (i in 0 until rings.size) assertEquals(View.VISIBLE, root.findViewById<View>(rings[i]).visibility)
        assertGlyph(UiR.drawable.fp_glyph_play, root, 1)
    }

    @Test
    fun playStateCarriesOnlyThePlayRing() {
        val parent = FrameLayout(context)
        val full = CoverViews.build(context.packageName, state(playing = false), 948, 1048)
        val root = full.apply(context, parent)
        CoverViews.playState(context.packageName, state(title = "Other", playing = true), null).reapply(context, root)
        assertGlyph(UiR.drawable.fp_glyph_pause, root, 1)
        assertGlyph(UiR.drawable.fp_glyph_previous, root, 0)
        assertEquals("Slow Comet", root.findViewById<TextView>(R.id.cover_title).text.toString())
        assertEquals(CoverLayout.of(948, 1048).ringD, root.findViewById<View>(rings[1]).layoutParams.width)
    }

    @Test
    fun theArtCarriesTheNowPlayingClickInEveryStateAndPlayStateSetsNone() {
        for (s in listOf(state(playing = true), state(playing = false), CoverState.NONE)) {
            val parent = FrameLayout(context)
            val root = CoverViews.build(context.packageName, s, 948, 1048, clicks = CoverClicks.of(context, s)).apply(context, parent)
            assertTrue(root.findViewById<View>(R.id.cover_art).hasOnClickListeners())
        }
        val parent = FrameLayout(context)
        val root = CoverViews.playState(context.packageName, state(), CoverClicks.of(context, state())).apply(context, parent)
        assertFalse(root.findViewById<View>(R.id.cover_art).hasOnClickListeners())
    }
}
