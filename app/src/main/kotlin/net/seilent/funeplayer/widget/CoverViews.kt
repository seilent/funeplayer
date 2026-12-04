package net.seilent.funeplayer.widget

import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.toArgb
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.cased
import net.seilent.funekit.kit.np.NpRect
import net.seilent.funeplayer.R
import net.seilent.funeplayer.engine.PlaybackIntents
import net.seilent.funeplayer.ui.R as UiR

class CoverClicks(val previous: PendingIntent, val play: PendingIntent?, val next: PendingIntent, val art: PendingIntent) {
    companion object {
        fun of(context: Context, s: CoverState): CoverClicks = CoverClicks(
            PlaybackIntents.previous(context),
            if (s.track == null) null else if (s.playing) CoverWidget.pause(context) else PlaybackIntents.play(context),
            PlaybackIntents.next(context),
            CoverLaunch.pending(context),
        )
    }
}

@RequiresApi(Build.VERSION_CODES.S)
object CoverViews {
    private val rings = intArrayOf(R.id.cover_ring0, R.id.cover_ring1, R.id.cover_ring2)
    private val glyphs = intArrayOf(R.id.cover_glyph0, R.id.cover_glyph1, R.id.cover_glyph2)
    private const val PLAY_RING = 1
    private const val NEXT_RING = 2

    fun glyphOf(playing: Boolean): Int = if (playing) UiR.drawable.fp_glyph_pause else UiR.drawable.fp_glyph_play

    fun build(
        packageName: String,
        state: CoverState,
        widthPx: Int,
        heightPx: Int,
        previous: Boolean = true,
        clicks: CoverClicks? = null,
    ): RemoteViews {
        val l = CoverLayout.of(widthPx, heightPx)
        val v = RemoteViews(packageName, R.layout.cover_widget)
        place(v, R.id.cover_art, l, l.art)
        state.art?.let { v.setImageViewBitmap(R.id.cover_art, it) }
        text(v, R.id.cover_artist, l, l.artist, if (state.track == null) "" else state.artist)
        text(v, R.id.cover_title, l, l.title, if (state.track == null) "" else state.title)
        for (i in 0 until l.rings) {
            place(v, rings[i], l, l.ring(i))
            val gl = l.glyphIn(i)
            size(v, glyphs[i], gl.w, gl.h)
            v.setViewLayoutMargin(glyphs[i], RemoteViews.MARGIN_LEFT, gl.x0.toFloat(), TypedValue.COMPLEX_UNIT_PX)
            v.setViewLayoutMargin(glyphs[i], RemoteViews.MARGIN_TOP, gl.y0.toFloat(), TypedValue.COMPLEX_UNIT_PX)
        }
        v.setImageViewResource(glyphs[0], UiR.drawable.fp_glyph_previous)
        v.setImageViewResource(glyphs[PLAY_RING], glyphOf(state.playing))
        v.setImageViewResource(glyphs[NEXT_RING], UiR.drawable.fp_glyph_next)
        if (!previous) v.setViewVisibility(rings[0], View.GONE)
        if (clicks != null) {
            v.setOnClickPendingIntent(rings[0], clicks.previous)
            v.setOnClickPendingIntent(rings[PLAY_RING], clicks.play)
            v.setOnClickPendingIntent(rings[NEXT_RING], clicks.next)
            v.setOnClickPendingIntent(R.id.cover_art, clicks.art)
        }
        return v
    }

    fun playState(packageName: String, state: CoverState, clicks: CoverClicks?): RemoteViews {
        val v = RemoteViews(packageName, R.layout.cover_widget)
        v.setImageViewResource(glyphs[PLAY_RING], glyphOf(state.playing))
        v.setOnClickPendingIntent(rings[PLAY_RING], clicks?.play)
        return v
    }

    private fun size(v: RemoteViews, id: Int, w: Int, h: Int) {
        v.setViewLayoutWidth(id, w.toFloat(), TypedValue.COMPLEX_UNIT_PX)
        v.setViewLayoutHeight(id, h.toFloat(), TypedValue.COMPLEX_UNIT_PX)
    }

    private fun place(v: RemoteViews, id: Int, l: CoverLayout, r: NpRect) {
        size(v, id, r.w, r.h)
        v.setViewLayoutMargin(id, RemoteViews.MARGIN_LEFT, (l.left + r.x0).toFloat(), TypedValue.COMPLEX_UNIT_PX)
        v.setViewLayoutMargin(id, RemoteViews.MARGIN_TOP, r.y0.toFloat(), TypedValue.COMPLEX_UNIT_PX)
    }

    private fun text(v: RemoteViews, id: Int, l: CoverLayout, t: CoverText, s: String) {
        v.setViewLayoutWidth(id, l.clip.w.toFloat(), TypedValue.COMPLEX_UNIT_PX)
        v.setViewLayoutMargin(id, RemoteViews.MARGIN_LEFT, (l.left + l.clip.x0).toFloat(), TypedValue.COMPLEX_UNIT_PX)
        v.setViewLayoutMargin(id, RemoteViews.MARGIN_TOP, t.top.toFloat(), TypedValue.COMPLEX_UNIT_PX)
        v.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_PX, t.px.toFloat())
        v.setFloat(id, "setLetterSpacing", t.em)
        v.setTextColor(id, Ink.white.copy(alpha = t.role.alpha).toArgb())
        v.setTextViewText(id, cased(s, t.role))
    }
}
