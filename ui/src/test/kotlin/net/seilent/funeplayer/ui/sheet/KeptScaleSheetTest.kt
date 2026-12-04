package net.seilent.funeplayer.ui.sheet

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import net.seilent.funekit.Fonts
import net.seilent.funekit.Roles
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Accent
import net.seilent.funekit.kit.Layout
import net.seilent.funekit.kit.Play
import net.seilent.funekit.kit.StatusInk
import net.seilent.funekit.kit.StatusState
import net.seilent.funekit.kit.StatusText
import net.seilent.funekit.kit.np.NpLayout
import net.seilent.funekit.kit.npStatus
import net.seilent.funekit.kit.roleStyle
import net.seilent.funekit.kit.statusLine
import net.seilent.funekit.kit.statusRow
import net.seilent.funekit.kit.word
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.sheet.Dev
import net.seilent.funekit.sheet.Mark
import net.seilent.funekit.sheet.Phones
import net.seilent.funekit.sheet.Render
import net.seilent.funekit.sheet.Sheet
import net.seilent.funekit.sheet.Tile
import net.seilent.funekit.api.Anchor
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.api.Row
import net.seilent.funekit.screens.music.nowplaying.NowPlayingModel
import net.seilent.funekit.screens.music.nowplaying.NpMeasure
import net.seilent.funekit.screens.music.nowplaying.NpShown
import net.seilent.funekit.screens.music.nowplaying.npFrame
import net.seilent.funekit.screens.music.nowplaying.npPage
import net.seilent.funekit.screens.music.nowplaying.npTimes
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.max
import net.seilent.funekit.kit.Ink as KitInk

private const val REVIEW = "#/funeplayer"

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class KeptScaleSheetTest {
    private val render = Render(File("build/sheets"))
    private val unitDensity = Density(1f)
    private val fonts = createFontFamilyResolver(RuntimeEnvironment.getApplication())
    private val measurer = TextMeasurer(fonts, unitDensity, LayoutDirection.Ltr)
    private val accent = Accent.forHue(Accent.defaultHue)
    private val white = KitInk.white

    private class Shot(val bmp: Bitmap, val s: Scale)

    private fun shot(dev: Dev, surface: Surface): Shot {
        val nav = Phones.nav(dev)
        val s = scale(dev.window(nav), nav, surface)
        val img = ImageBitmap(dev.w, dev.h)
        CanvasDrawScope().draw(unitDensity, LayoutDirection.Ltr, Canvas(img), Size(dev.w.toFloat(), dev.h.toFloat())) {
            drawRect(KitInk.bg)
            nowPlaying(s)
        }
        return Shot(img.asAndroidBitmap(), s)
    }

    private fun nextCount(s: Scale) = (if (s.navOn) s.board.npNextNavCount else s.board.npNextCount).toInt()

    private fun nextBase(s: Scale, i: Int) = s.board.npTitleY + Tok.npNextDrop + i * Tok.npNextLinePitch

    private fun DrawScope.nowPlaying(s: Scale) {
        val g = NpLayout(s)
        val m = NowPlayingModel()
        val rows = listOf(Row(1, Kind.Song, TITLE, ARTIST, null, durationMs = TRACK_MS.toLong(), album = ALBUM)) +
            (1..g.nextTracks).map { Row(1L + it, Kind.Song, "next $it", ARTIST, null, durationMs = TRACK_MS.toLong(), album = ALBUM) }
        m.feed(PlayerState(queueSize = rows.size, index = 0, track = 1, anchor = Anchor((ELAPSED_MS * RATE / MS_PER_S).toLong(), RATE, 0, false, TRACK_MS.toLong())))
        m.sync(NpShown.of(rows), 0)
        m.resetFocus(0)
        val measure = NpMeasure(g, measurer, fonts, unitDensity, null)
        val ink = measure.ink(m.shown, false)
        val time = measure.time(npTimes(g, m, 0, 0))
        npPage(g, npFrame(m, g, 0, false), ink, time, null, null, accent, false, false, null)
        status(s)
    }

    private fun DrawScope.status(s: Scale) {
        val box = npStatus(s)
        val line = statusLine(s, box)
        val style = roleStyle(Roles.time, s, unitDensity, white, Tok.alpha_full).merge(
            Fonts.style(Roles.time, line.textPx, unitDensity, Roles.time.tracking * s.ppu),
        )
        fun m(t: String) = measurer.word(t, Roles.time, style, fonts, unitDensity, null, s.board.fontHanMinPx)
        val st = StatusState(CLOCK, BATTERY, false, Play.Playing, false, NONE, NONE)
        statusRow(StatusInk(st, StatusText(m(CLOCK), m("$BATTERY%"), null), line, s, box), accent, false, Tok.alpha_full)
    }

    private fun f1(v: Float) = "%.1f".format(v)

    private fun gap(top: Float, bottom: Float, p: Float) = "${f1(bottom - top)} u, ${px(bottom, p) - px(top, p)} px"

    private fun numbers(dev: Dev, s: Scale): List<String> {
        val b = s.board
        val p = s.stdPpu
        val mm = p / Phones.ppi(dev) * MM_PER_IN
        val artBottom = b.npArtTop + b.npArt
        val barBottom = artBottom + Tok.npBarGap + Tok.npBarHeight
        val lastNext = nextBase(s, max(nextCount(s) - 1, 0))
        val ringTop = Layout.npRingCy(s) - Tok.npRing / HALF
        return listOf(
            "${dev.w}x${dev.h}, ${Phones.ppi(dev)} ppi, ${Phones.nav(dev).name}, ${"%.5f".format(p)} px/u, 1 u = ${"%.3f".format(mm)} mm, canvas ${"%.2f".format(s.w)} x ${"%.2f".format(s.h)} u",
            "art ${px(b.npArt, p)} px (${f1(b.npArt)} u, ${f1(b.npArt * mm)} mm)",
            "back ring to artist line ${gap(Tok.npBackRingY + Tok.npBackRing, b.npArtistY, p)}",
            "bar to time line ${gap(barBottom, b.npProgressY + Tok.npTimeBaseline, p)}",
            "art to title line ${gap(artBottom, b.npTitleY, p)}",
            "last next line to the rings ${gap(lastNext, ringTop, p)}",
            "rings end at ${f1(Tok.npRingCx2 + Tok.npRing / HALF)} u of ${f1(s.w)} u",
        )
    }

    private fun canvasLine(s: Scale): List<Mark> {
        val line = px(Tok.canvasW, s.ppu)
        return if (line < s.widthPx) listOf(Mark("funeOS canvasW ${Tok.canvasW.toInt()} u, x $line px", line, 0, line + 1, s.heightPx, Tok.color_pageHeader)) else emptyList()
    }

    private fun tile(file: String, option: String, dev: Dev, surface: Surface, notes: List<String> = emptyList()): Tile {
        val sh = shot(dev, surface)
        return render.tile(F, file, option, numbers(dev, sh.s) + notes, sh.bmp, canvasLine(sh.s), Phones.sheetPpu(dev))
    }

    @Test
    fun keptSurfaces() {
        val a105 = Phones.a105
        val tall = Phones.p2160Page
        val taller = Phones.p2520Page
        val tiles = listOf(
            tile("a105-nowplaying", "A105 now playing, today (the reference)", a105, Surface.NowPlaying),
            tile("1080x2160-fit", "(a) home's size, 1080 x 2160 phone", tall, Surface.NowPlaying, listOf(FIT_NOTE)),
            tile("1080x2160-page", "(b) the drawer's size, 1080 x 2160 phone", tall, Surface.Page, listOf(PAGE_NOTE, FREE_NOTE)),
            tile("1080x2520-fit", "(a) home's size, 1080 x 2520 phone", taller, Surface.NowPlaying, listOf(FIT_NOTE)),
            tile("1080x2520-page", "(b) the drawer's size, 1080 x 2520 phone", taller, Surface.Page, listOf(PAGE_NOTE, FREE_NOTE, SPEC_NOTE)),
        )
        render.write(Sheet(F, "nowplaying", listOf(KEPT, SAME_SIZE, FORM), tiles))
        render.index(F, listOf(
            "# Kept surfaces on phones",
            "",
            KEPT,
            "",
            "- $REVIEW/scale/$F `$F/nowplaying.png`: now playing on the A105, then the 1080 x 2160 phone and the 1080 x 2520 phone, each at (a) home's size and (b) the drawer's size, all at the same mm scale; each caption lists px per u, the art size and the gaps between the back ring, the art, the title and the rings",
            "- clean tiles at device px: $REVIEW/scale/$F/tiles",
            "",
            FORM,
        ))
    }

    companion object {
        const val F = "phonescale-kept"
        private const val HALF = 2f
        private const val MM_PER_IN = 25.4f
        private const val ELAPSED_MS = 5000
        private const val TRACK_MS = 180000
        private const val RATE = 48000
        private const val MS_PER_S = 1000
        private const val BATTERY = 100
        private const val NONE = -1
        private const val CLOCK = "12:00"
        private const val ARTIST = "artist name"
        private const val ALBUM = "album title"
        private const val TITLE = "track title"
        private const val KEPT = "Now playing, lyrics, the saver, the volume and adjust overlays, the keyboard, the pull down and the lock screen on phones take (a) home's size, funeOS's layout as it is; (b) the drawer's size needs new width and height rules first."
        private const val SAME_SIZE = "Every tile is drawn at the 1080 x 2160 phone's px per mm: a tile's px are scaled by its ppi against that phone's, so a u looks as large on the sheet as on the device."
        private const val FORM = "Drawn from the funeOS v0.4.4 now playing render (its rings with the press disc at scale 1, the back ring, the times and bar) on the kit's rings, glyphs, words and npStatus row: plain ground (BACKDROP_FALLBACK), art as the color.tile placeholder, ring 0 focused as reset_focus leaves it, shuffle and repeat off, a 3:00 track 5 s in."
        private const val FIT_NOTE = "the fit base: home's px per u, funeOS's 240 u layout as written"
        private const val PAGE_NOTE = "the page base: funeOS's 240 u layout unchanged on the wider and taller canvas; the white line is funeOS's 240 u canvas edge; STATUS follows the window width (kit statusLine)"
        private const val FREE_NOTE = "artist, album and art (free tokens) take the fit board's values (phone scale rule), the bar follows the art, while the times, title and rings follow the taller canvas"
        private const val SPEC_NOTE = "ppi from the panel spec, not read on the device"
    }
}
