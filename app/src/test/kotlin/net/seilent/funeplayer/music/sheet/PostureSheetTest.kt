package net.seilent.funeplayer.music.sheet

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.Fonts
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Roles
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Accent
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.Play
import net.seilent.funekit.kit.Scheme
import net.seilent.funekit.kit.StatusInk
import net.seilent.funekit.kit.StatusState
import net.seilent.funekit.kit.StatusText
import net.seilent.funekit.kit.art.decodeArt
import net.seilent.funekit.kit.motion.npInk
import net.seilent.funekit.kit.np.NpLayout
import net.seilent.funekit.kit.npStatus
import net.seilent.funekit.kit.roleStyle
import net.seilent.funekit.kit.statusLine
import net.seilent.funekit.kit.word
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.screens.music.sheet.MusicScenes
import net.seilent.funekit.sheet.Dev
import net.seilent.funekit.sheet.Mark
import net.seilent.funekit.sheet.Sheet
import net.seilent.funekit.sheet.Tile
import net.seilent.funekit.api.Anchor
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.api.Row
import net.seilent.funekit.screens.music.nowplaying.NP_PARTS
import net.seilent.funekit.screens.music.nowplaying.NowPlayingModel
import net.seilent.funekit.screens.music.nowplaying.NpFrame
import net.seilent.funekit.screens.music.nowplaying.NpHalf
import net.seilent.funekit.screens.music.nowplaying.NpInk
import net.seilent.funekit.screens.music.nowplaying.NpMeasure
import net.seilent.funekit.screens.music.nowplaying.NpPart
import net.seilent.funekit.screens.music.nowplaying.NpShown
import net.seilent.funekit.screens.music.nowplaying.NpSplit
import net.seilent.funekit.screens.music.nowplaying.NpTimeInk
import net.seilent.funekit.screens.music.nowplaying.npBackRing
import net.seilent.funekit.screens.music.nowplaying.npFrame
import net.seilent.funekit.screens.music.nowplaying.npHalf
import net.seilent.funekit.screens.music.nowplaying.npPage
import net.seilent.funekit.screens.music.nowplaying.npParts
import net.seilent.funekit.screens.music.nowplaying.npTimes
import net.seilent.funekit.screens.posture.Fold
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val REVIEW = "#/funeplayer"

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class PostureSheetTest {
    private val sc = MusicScenes()
    private val accentOff = true
    private val accent = Accent.color(Accent.defaultHue, accentOff)
    private val none = Insets(0, 0, 0, 0)
    private val cases = listOf(
        Dev("${W}x$H", "main panel $W x $H", W, H, listOf(Nav.None)),
        Dev("${W}x$H-nav", "main panel $W x $H, 3 button bar $BAR px", W, H, listOf(Nav.Buttons), probed = Nav.Buttons, navPx = BAR),
    )

    init {
        Ink.scheme = Scheme.Dark
    }

    private val rows: List<Row> = runBlocking {
        val v = sc.fake.library.view()
        val a = v.page(Listing.Albums, ALBUM, 1).rows.first()
        v.page(Listing.AlbumTracks(a.id), 0, NEXT_ROWS).rows
    }

    private class Form(val id: String, val option: String, val band: Boolean, val upperWords: String, val lowerWords: String)

    private val forms = listOf(
        Form(
            "a", "(a) the art block on top, the controls below", true,
            "STATUS row, back ring, FROM, artist, album, art, lyrics mark",
            "progress bar, times, title, coming up lines, the three rings",
        ),
        Form(
            "b", "(b) everything but the rings on top, the rings below", false,
            "STATUS row, back ring, FROM, artist, album, art, lyrics mark, progress bar, times, title, coming up lines",
            "the three rings",
        ),
    )

    private fun halves(dev: Dev, nav: Nav, form: Form, whole: Scale): List<NpHalf>? {
        if (form.band) return NpSplit.of(dev.window(nav), nav, Fold(FOLD, FOLD), whole.left)?.halves
        val up = scale(Window(W, FOLD, Dev.SDK, none, none, none, none, none), nav, Surface.NowPlaying)
        val low = scale(Window(W, H - FOLD, Dev.SDK, none, Insets(0, 0, 0, dev.navBottom(nav)), none, none, none), nav, Surface.NowPlaying)
        val lg = NpLayout(low)
        val cut = lg.ringYU - Tok.npRing / HALF
        return listOf(
            NpHalf(NpLayout(up), up.left - whole.left, 0, 0, NP_PARTS - NpPart.Rings, Float.NEGATIVE_INFINITY, cut),
            NpHalf(lg, low.left - whole.left, FOLD, 0, setOf(NpPart.Rings), cut, Float.POSITIVE_INFINITY),
        )
    }

    private class Drawn(val g: NpLayout, val f: NpFrame, val ink: NpInk, val time: NpTimeInk, val art: ImageBitmap?, val status: StatusInk)

    private fun art(ref: ArtRef?, side: Int): ImageBitmap? = runBlocking {
        ref?.let { sc.fake.library.view().art(it, side) }?.let { decodeArt(it, side) }?.asImageBitmap()
    }

    private fun status(s: Scale): StatusInk {
        val box = npStatus(s)
        val line = statusLine(s, box)
        val style = roleStyle(Roles.time, s, sc.density, Ink.white, Tok.alpha_full).merge(Fonts.style(Roles.time, line.textPx, sc.density, Roles.time.tracking * s.ppu))
        fun w(t: String) = sc.measurer.word(t, Roles.time, style, sc.fonts, sc.density, null, s.board.fontHanMinPx)
        return StatusInk(StatusState(CLOCK, BATTERY, false, Play.Playing, false, -1, -1), StatusText(w(CLOCK), w("$BATTERY%"), null), line, s, box)
    }

    private fun frameAt(t: Long): Long = (t + FRAME - 1) / FRAME * FRAME

    private fun drawn(g: NpLayout): Drawn {
        val s = g.s
        val shown = rows.take(1 + g.nextTracks)
        val t = shown.first()
        val m = NowPlayingModel()
        m.feed(PlayerState(queueSize = shown.size, index = 0, track = t.id, playing = true, anchor = Anchor(0, RATE, 0, false, t.durationMs ?: 0L)))
        m.sync(NpShown.of(shown), OPEN)
        m.resetFocus(OPEN)
        m.mark = runBlocking { sc.fake.lyrics.lyrics(t.id) } != null
        val land = frameAt(OPEN + npInk() + Tok.motion_t7Rest.toLong())
        if (OPEN + SHOT >= land) m.touched(land)
        val at = OPEN + SHOT
        val measure = NpMeasure(g, sc.measurer, sc.fonts, sc.density, sc.covers)
        return Drawn(g, npFrame(m, g, at, false), measure.ink(m.shownAt(at), false), measure.time(npTimes(g, m, at, 0L)), art(t.art, g.artSide), status(s))
    }

    private fun DrawScope.parts(d: Drawn, parts: Set<NpPart>) =
        npParts(d.g, d.f, d.ink, d.time, d.art, d.status, accent, accentOff, false, null, parts)

    private fun DrawScope.backRing(h: NpHalf, d: Drawn) {
        if (NpPart.Back in h.parts) translate(h.x.toFloat(), (h.y - h.dy).toFloat()) { npBackRing(h.g, d.f.back, 1f, null, originClip = h.flat) }
    }

    private fun DrawScope.placed(s: Scale, y: Int, block: DrawScope.() -> Unit) {
        translate(s.left.toFloat(), y.toFloat()) {
            clipRect(0f, 0f, s.widthPx.toFloat(), s.heightPx.toFloat()) { block() }
        }
    }

    private fun geometry(w: Int, h: Int, s: Scale, what: String) =
        "$what $w x $h px, ppu ${"%.4f".format(s.ppu)}, canvas ${"%.2f".format(s.w)} x ${"%.2f".format(s.h)} u, left ${s.left} px, ${s.widthPx} px wide"

    private fun u(v: Float) = "%.2f".format(v)

    private fun f1(v: Float) = "%.1f".format(v)

    private fun marks(dev: Dev, nav: Nav): List<Mark> {
        val out = mutableListOf(Mark("fold y $FOLD px", 0, FOLD, W, FOLD, Tok.accent_h300))
        val bar = dev.navBottom(nav)
        if (bar > 0) out += Mark("3 button bar $bar px", 0, H - bar, W, H, Tok.accent_h120)
        return out
    }

    private fun split(dev: Dev, nav: Nav, form: Form, whole: Scale): Tile {
        val bar = dev.navBottom(nav)
        val hs = halves(dev, nav, form, whole)
            ?: return flat(dev, nav, whole, form.id, "${form.option}, as (c)", "the bar $bar px is taller than the band's empty space, so (a) takes (c)")
        val (uh, lh) = hs
        val up = drawn(uh.g)
        val low = drawn(lh.g)
        val lg = lh.g
        val dy = lh.dy
        val cut = uh.to
        val placedAt = if (form.band) {
            val next = if (lg.nextLines > 0) ", coming up ${lg.nextBase(0) - dy}" else ""
            "laid out with NAV BAR OFF and drawn $dy px up, clipped at ${lh.clip} px: bar top ${lg.bar.y0 - dy}, times ${lg.timeBase - dy}, title ${lg.titleY - dy}$next, ring centre ${lg.ringCy - dy} px"
        } else {
            "each where its own page puts it, the rings at ${u(lg.ringYU)} u = ${lg.ringCy} px"
        }
        val notes = mutableListOf(
            geometry(W, FOLD, uh.g.s, "upper half"),
            geometry(W, H - FOLD, lg.s, "lower half") + if (bar > 0) ", its bar $bar px" else "",
            "fold y $FOLD px, zero height (likely, not read on the device)",
            "upper half: ${form.upperWords}, each where its own page puts it, the cut at ${u(cut)} u = ${px(cut, uh.g.p)} px",
            "lower half: ${form.lowerWords}, $placedAt, ${lg.nextLines} coming up lines",
        )
        if (NpPart.Title in lh.parts) {
            val ringTop = lg.ringCy - dy - lg.ringD / HALF
            val text = (if (lg.nextLines > 0) lg.nextBase(lg.nextLines - 1) else lg.titleY) - dy
            notes += if (ringTop < text) {
                "the ring top ${f1(ringTop)} px is above the last text baseline $text px, so the rings cross the text"
            } else {
                "no overlap: the ring top ${f1(ringTop)} px is ${f1(ringTop - text)} px under the last text baseline $text px"
            }
        }
        return sc.render.tile(FOLDER, "${dev.id}-${form.id}", form.option, notes, sc.draw(dev) {
            placed(whole, 0) {
                backRing(uh, up)
                backRing(lh, low)
                npHalf(uh) { parts(up, uh.parts - NpPart.Back) }
                npHalf(lh) { parts(low, lh.parts - NpPart.Back) }
            }
        }, marks(dev, nav), whole.stdPpu, null)
    }

    private fun flat(dev: Dev, nav: Nav, s: Scale, id: String = "c", option: String = "(c) no change", why: String? = null): Tile {
        val d = drawn(NpLayout(s))
        val notes = listOfNotNull(
            geometry(W, H, s, "whole panel"),
            "fold y $FOLD px, zero height (likely, not read on the device)",
            why,
            "no change: the page as when flat, across the fold, the rings at ${u(d.g.ringYU)} u = ${d.g.ringCy} px, ${d.g.nextLines} coming up lines",
        )
        return sc.render.tile(FOLDER, "${dev.id}-$id", option, notes, sc.draw(dev) {
            placed(s, 0) { npPage(d.g, d.f, d.ink, d.time, d.art, d.status, accent, accentOff, false, null) }
        }, marks(dev, nav), s.stdPpu, null)
    }

    @Test
    fun posture() {
        val lines = mutableListOf("# Half folded now playing", "", "Folder: $LINK", "")
        for (dev in cases) {
            val nav = dev.modes.first()
            val s = scale(dev.window(nav), nav, Surface.NowPlaying)
            val tiles = forms.map { split(dev, nav, it, s) } + flat(dev, nav, s)
            sc.render.write(Sheet(FOLDER, dev.id, listOf("Half folded now playing, ${dev.label}, the fold at y $FOLD px: (a), (b) and (c) side by side"), tiles))
            lines += "- `${dev.id}.png`: the three tiles below side by side, ${dev.label}, the fold outlined at y $FOLD px"
            tiles.forEach { lines += "- `${it.path.removePrefix("$FOLDER/")}`: ${it.option}" }
            lines += ""
        }
        lines += FORMS
        sc.render.index(FOLDER, lines)
    }

    private companion object {
        const val FOLDER = "posture"
        val LINK = REVIEW + "/" + FOLDER
        const val W = 1080
        const val H = 2520
        const val FOLD = 1260
        const val BAR = 132
        const val HALF = 2f
        const val ALBUM = 0
        const val NEXT_ROWS = 8
        const val OPEN = 4000L
        const val SHOT = 1000L
        const val FRAME = 16L
        const val RATE = 48000
        const val CLOCK = "12:00"
        const val BATTERY = 100
        const val FORMS = "With the phone half folded and standing on a table: " +
            "(a) the top half shows the art with the artist and album, the bottom half the progress, times, title and the three round buttons, each half at its own size; " +
            "(b) everything but the three buttons on top, the buttons alone below; " +
            "(c) no change, the screen as when flat. (a), built."
    }
}
