package net.seilent.funeplayer.widget.sheet

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import android.widget.FrameLayout
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.sheet.Render
import net.seilent.funekit.sheet.Sheet
import net.seilent.funekit.sheet.argb
import net.seilent.funeplayer.widget.CoverLayout
import net.seilent.funeplayer.widget.CoverState
import net.seilent.funeplayer.widget.CoverViews
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class CoverSheetTest {
    private val context = RuntimeEnvironment.getApplication()
    private val render = Render(File("build/sheets"))
    private val folder = "cover"

    private class Size(val id: String, val label: String, val w: Int, val h: Int)

    private val sizes = listOf(
        Size("f2", "Flip B cover, 352 x 339 dp at 2.375", 836, 805),
        Size("f5", "Flip B cover, full 948 x 1048 px", 948, 1048),
    )

    private fun art(side: Int): Bitmap {
        val b = Bitmap.createBitmap(side, side, Bitmap.Config.RGB_565)
        val p = Paint()
        p.shader = LinearGradient(0f, 0f, side.toFloat(), side.toFloat(), argb(Tok.accent_h0, Tok.alpha_full), argb(Tok.color_tile, Tok.alpha_full), Shader.TileMode.CLAMP)
        Canvas(b).drawRect(0f, 0f, side.toFloat(), side.toFloat(), p)
        return b
    }

    private fun draw(s: CoverState, w: Int, h: Int, previous: Boolean): Bitmap {
        val parent = FrameLayout(context)
        val v = CoverViews.build(context.packageName, s, w, h, previous).apply(context, parent)
        parent.addView(v)
        parent.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        parent.layout(0, 0, w, h)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        parent.draw(Canvas(b))
        return b
    }

    @Test
    fun cover() {
        val lines = mutableListOf("# Cover widget", "")
        for (z in sizes) {
            val l = CoverLayout.of(z.w, z.h)
            val a = art(l.art.w)
            val artist = "Amber Field"
            val cases = listOf(
                Triple("playing", CoverState(7, "Slow Comet", artist, true, a), true),
                Triple("playing-noprev", CoverState(7, "Slow Comet", artist, true, a), false),
                Triple("paused", CoverState(7, "Slow Comet", artist, false, a), true),
                Triple("noart", CoverState(7, "Slow Comet", artist, true, null), true),
                Triple("long", CoverState(7, "A Title Long Enough To Run Past The Text Clip On The Right", artist, true, a), true),
                Triple("cjk", CoverState(7, "夜に駆ける", "ヨルシカ", true, a), true),
                Triple("rtl", CoverState(7, "שלום עולם", "Amber Field", true, a), true),
                Triple("nothing", CoverState.NONE, true),
            )
            val tiles = cases.map { (name, s, previous) ->
                val bmp = draw(s, z.w, z.h, previous)
                val notes = listOf(
                    "${z.w} x ${z.h} px, ppu ${"%.4f".format(l.s.stdPpu)}, canvas ${l.widthPx} px from x ${l.left}",
                    if (previous) "previous, play or pause, next" else "play or pause and next only",
                )
                render.tile(folder, "${z.id}-$name", name, notes, bmp, emptyList(), l.s.stdPpu)
            }
            render.write(Sheet(folder, z.id, listOf("Cover widget, ${z.label}"), tiles))
            lines += "- `${z.id}.png`: ${z.label}, ${tiles.size} tiles in `tiles/${z.id}-*.png`"
        }
        render.index(folder, lines)
    }
}
