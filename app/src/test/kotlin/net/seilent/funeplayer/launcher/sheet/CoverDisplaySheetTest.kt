package net.seilent.funeplayer.launcher.sheet

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.Fonts
import net.seilent.funekit.Nav
import net.seilent.funekit.Roles
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Accent
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.Play
import net.seilent.funekit.kit.Scheme
import net.seilent.funekit.kit.StatusInk
import net.seilent.funekit.kit.StatusState
import net.seilent.funekit.kit.StatusText
import net.seilent.funekit.kit.art.decodeArt
import net.seilent.funekit.kit.chrome
import net.seilent.funekit.kit.chromeOf
import net.seilent.funekit.kit.home.HomeGeo
import net.seilent.funekit.kit.home.HomeMenu
import net.seilent.funekit.kit.home.homeInk
import net.seilent.funekit.kit.home.homeMenu
import net.seilent.funekit.kit.motion.npInk
import net.seilent.funekit.kit.np.NpLayout
import net.seilent.funekit.kit.npStatus
import net.seilent.funekit.kit.quickplay.QpData
import net.seilent.funekit.kit.quickplay.QpItem
import net.seilent.funekit.kit.quickplay.QpKind
import net.seilent.funekit.kit.quickplay.QpLayout
import net.seilent.funekit.kit.quickplay.QuickplayState
import net.seilent.funekit.kit.quickplay.qpAlpha
import net.seilent.funekit.kit.quickplay.qpBoxes
import net.seilent.funekit.kit.quickplay.qpFront
import net.seilent.funekit.kit.quickplay.qpInk
import net.seilent.funekit.kit.quickplay.qpMenu
import net.seilent.funekit.kit.quickplay.qpOff
import net.seilent.funekit.kit.quickplay.qpPanel
import net.seilent.funekit.kit.quickplay.qpTiles
import net.seilent.funekit.kit.roleStyle
import net.seilent.funekit.kit.statusLine
import net.seilent.funekit.kit.touch.ListTouch
import net.seilent.funekit.kit.word
import net.seilent.funekit.scale
import net.seilent.funekit.screens.music.sheet.MusicScenes
import net.seilent.funekit.sheet.Dev
import net.seilent.funekit.sheet.Sheet
import net.seilent.funekit.sheet.Tile
import net.seilent.funekit.api.Anchor
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.api.Row
import net.seilent.funekit.screens.host.ApiQuickplay
import net.seilent.funeplayer.launcher.ui.HomeKey
import net.seilent.funeplayer.launcher.ui.homeSub
import net.seilent.funekit.screens.music.HUB_ALBUMS
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.headerWord
import net.seilent.funekit.screens.music.hub.HUB_SONGS
import net.seilent.funekit.screens.music.hub.look
import net.seilent.funekit.screens.music.nowplaying.NowPlayingModel
import net.seilent.funekit.screens.music.nowplaying.NpMeasure
import net.seilent.funekit.screens.music.nowplaying.NpShown
import net.seilent.funekit.screens.music.nowplaying.npFrame
import net.seilent.funekit.screens.music.nowplaying.npPage
import net.seilent.funekit.screens.music.nowplaying.npTimes
import net.seilent.funekit.screens.music.pivots
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.coroutines.EmptyCoroutineContext
import net.seilent.funekit.kit.touch.Kind as TouchKind

private const val REVIEW = "#/funeplayer"

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class CoverDisplaySheetTest {
    private val sc = MusicScenes()
    private val accentOff = true
    private val accent = Accent.color(Accent.defaultHue, accentOff)
    private val keys = listOf(HomeKey.Music, HomeKey.Playlists, HomeKey.History)
    private val sizes = listOf(
        Dev("948x1048", "cover panel 948 x 1048", 948, 1048, listOf(Nav.None)),
        Dev("720x748", "cover panel 720 x 748", 720, 748, listOf(Nav.None)),
    )

    init {
        Ink.scheme = Scheme.Dark
    }

    private class Track(val rows: List<Row>, val item: QpItem)

    private val track: Track = runBlocking {
        val v = sc.fake.library.view()
        val a = v.page(Listing.Albums, ALBUM, 1).rows.first()
        val rows = v.page(Listing.AlbumTracks(a.id), 0, NEXT_ROWS).rows
        val t = rows.first()
        Track(rows, QpItem(QpKind.Song, t.id, t.title, t.art))
    }

    private val data: QpData = runBlocking {
        ApiQuickplay(sc.fake.library, sc.fake.player, sc.fake.quickplay).load(Tok.quickplay_tiles.toInt())
    }.copy(playing = track.item)

    private fun surface(dev: Dev, surface: Surface): Scale = scale(dev.window(Nav.None), Nav.None, surface)

    private fun art(ref: ArtRef?, side: Int): ImageBitmap? = runBlocking {
        ref?.let { sc.fake.library.view().art(it, side) }?.let { decodeArt(it, side) }?.asImageBitmap()
    }

    private fun DrawScope.placed(s: Scale, block: DrawScope.() -> Unit) {
        translate(s.left.toFloat(), 0f) {
            clipRect(0f, 0f, s.widthPx.toFloat(), s.heightPx.toFloat()) { block() }
        }
    }

    private fun notes(dev: Dev, s: Scale, note: String) = listOf(
        "${dev.w} x ${dev.h} px, ppu ${"%.4f".format(s.ppu)}, canvas ${"%.2f".format(s.w)} x ${"%.2f".format(s.h)} u, left ${s.left} px, ${s.widthPx} px wide",
        note,
    )

    private fun tile(dev: Dev, kind: String, s: Scale, note: String, block: DrawScope.() -> Unit): Tile =
        sc.render.tile(FOLDER, "${dev.id}-$kind", kind, notes(dev, s, note), sc.draw(dev) { placed(s, block) }, emptyList(), s.stdPpu, null)

    private class Qp(val l: QpLayout, val st: QuickplayState, val touch: ListTouch)

    private fun quickplay(s: Scale): Qp {
        val qink = qpInk(sc.measurer, sc.fonts, s, sc.density)
        val l = QpLayout(s, qpTiles(data), qink.hint.size)
        val st = QuickplayState().also { it.data = data }
        for (i in 0 until l.count) {
            val side = l.rect(i, 0L).w
            val ref = l.tiles[i].item.art as? ArtRef ?: continue
            st.putArt(ref, side, art(ref, side))
        }
        st.focus = 0
        st.rest(0L, 0)
        val touch = ListTouch(TouchKind.Quickplay, LazyListState(0, 0), s, CoroutineScope(EmptyCoroutineContext))
        return Qp(l, st, touch)
    }

    private fun home(dev: Dev): Tile {
        val s = surface(dev, Surface.Home)
        val ink = homeInk(sc.measurer, sc.fonts, s, sc.density, keys, homeSub(""))
        val geo = HomeGeo(s, keys.size)
        val menu = HomeMenu(keys.size)
        val q = quickplay(s)
        val qink = qpInk(sc.measurer, sc.fonts, s, sc.density)
        val boxes = qpBoxes(sc.measurer, sc.fonts, q.l, sc.density, sc.covers)
        val off = qpOff(q.touch, q.st, q.l)
        return tile(dev, "home", s, HOME_NOTE) {
            qpPanel(q.l, qink, q.st, boxes, 0f, qpAlpha(0f, 1f), false, q.st.look(q.l, 0L), off)
            homeMenu(ink, menu, geo, menu.restAt(0L, true), null)
        }
    }

    private fun front(dev: Dev): Tile {
        val s = surface(dev, Surface.Home)
        val ink = homeInk(sc.measurer, sc.fonts, s, sc.density, keys, homeSub(""))
        val geo = HomeGeo(s, keys.size)
        val menu = HomeMenu(keys.size)
        val q = quickplay(s)
        val qink = qpInk(sc.measurer, sc.fonts, s, sc.density)
        val boxes = qpBoxes(sc.measurer, sc.fonts, q.l, sc.density, sc.covers)
        return tile(dev, "quickplay", s, QP_NOTE) {
            qpMenu(ink, menu, geo, 1f, true, 0L, 0f)
            qpFront(q.l, qink, q.st, boxes, q.touch, q.st.look(q.l, 0L))
        }
    }

    private fun hub(dev: Dev, pivot: Int, kind: String, note: String): Tile {
        val s = surface(dev, Surface.Page)
        val (m, d) = sc.hub(s, pivot, accentOff)
        sc.fill(m, d)
        val c = chromeOf(sc.measurer, sc.fonts, s, sc.density, MusicPage.Hub.headerWord ?: "", MusicPage.Hub.pivots, sc.covers).also { it.select(pivot) }
        return tile(dev, kind, s, note) {
            chrome(c, 0L)
            with(d) { content(pivot, 0L, true, null, "page") { r -> m.look(pivot, r, 0L, true) } }
        }
    }

    private fun status(s: Scale): StatusInk {
        val box = npStatus(s)
        val line = statusLine(s, box)
        val style = roleStyle(Roles.time, s, sc.density, Ink.white, Tok.alpha_full).merge(Fonts.style(Roles.time, line.textPx, sc.density, Roles.time.tracking * s.ppu))
        fun w(t: String) = sc.measurer.word(t, Roles.time, style, sc.fonts, sc.density, null, s.board.fontHanMinPx)
        return StatusInk(StatusState(CLOCK, BATTERY, false, Play.Playing, false, -1, -1), StatusText(w(CLOCK), w("$BATTERY%"), null), line, s, box)
    }

    private fun frameAt(t: Long): Long = (t + FRAME - 1) / FRAME * FRAME

    private fun nowPlaying(dev: Dev): Tile {
        val s = surface(dev, Surface.NowPlaying)
        val g = NpLayout(s)
        val rows = track.rows.take(1 + g.nextTracks)
        val t = rows.first()
        val m = NowPlayingModel()
        m.feed(PlayerState(queueSize = rows.size, index = 0, track = t.id, playing = true, anchor = Anchor(0, RATE, 0, false, t.durationMs ?: 0L)))
        m.sync(NpShown.of(rows), OPEN)
        m.resetFocus(OPEN)
        m.mark = runBlocking { sc.fake.lyrics.lyrics(t.id) } != null
        val land = frameAt(OPEN + npInk() + Tok.motion_t7Rest.toLong())
        if (OPEN + SHOT >= land) m.touched(land)
        val at = OPEN + SHOT
        val measure = NpMeasure(g, sc.measurer, sc.fonts, sc.density, sc.covers)
        val ink = measure.ink(m.shownAt(at), false)
        val time = measure.time(npTimes(g, m, at, 0L))
        val f = npFrame(m, g, at, false)
        val a = art(t.art, g.artSide)
        val st = status(s)
        return tile(dev, "np", s, NP_NOTE) {
            npPage(g, f, ink, time, a, st, accent, accentOff, false, null)
        }
    }

    @Test
    fun coverDisplay() {
        val lines = mutableListOf("# Cover screen", "", "Folder: $LINK", "")
        for (dev in sizes) {
            val tiles = listOf(
                home(dev),
                front(dev),
                hub(dev, HUB_ALBUMS, "hub-albums", ALBUMS_NOTE),
                hub(dev, HUB_SONGS, "hub-songs", SONGS_NOTE),
                nowPlaying(dev),
            )
            sc.render.write(Sheet(FOLDER, dev.id, listOf("Cover screen, ${dev.label}: home, Quickplay, the music hub on ALBUMS and SONGS, now playing"), tiles))
            lines += "- `${dev.id}.png`: the five tiles below side by side, ${dev.label}"
            tiles.forEach { lines += "- `${it.path.removePrefix("$FOLDER/")}`: ${it.option}, ${it.notes.last()}" }
            lines += ""
        }
        lines += HOME_ONLY
        lines += ""
        lines += TAP
        lines += LOCKED
        sc.render.index(FOLDER, lines)
    }

    private companion object {
        const val FOLDER = "coverdisplay"
        val LINK = REVIEW + "/" + FOLDER
        const val ALBUM = 0
        const val NEXT_ROWS = 8
        const val OPEN = 4000L
        const val SHOT = 1000L
        const val FRAME = 16L
        const val RATE = 48000
        const val CLOCK = "12:00"
        const val BATTERY = 100
        const val HOME_NOTE = "home with music, playlists and history only (no apps, no settings), the Quickplay peek, a track playing so the ring is lit; the STATUS row not drawn"
        const val QP_NOTE = "Quickplay in front, the playing track first, the focus on it; the STATUS row not drawn"
        const val ALBUMS_NOTE = "the music hub on ALBUMS, the grid on the cover's columns, the captions on V1's funeOS v0.4.5 pitch 12 u and band 27 u; the STATUS row not drawn"
        const val SONGS_NOTE = "the music hub on SONGS; the STATUS row not drawn"
        const val NP_NOTE = "now playing at rest on the playing track, 1000 ms after it opened from the home ring, with its STATUS row; the coming up lines at V1's funeOS v0.4.5 size 11 u, the repeat ring on the funeOS v0.4.5 glyphs"
        const val HOME_ONLY = "The cover home has music, playlists and history, with no apps and no settings."
        const val TAP = "- A tap on the widget's art opens now playing on the cover."
        const val LOCKED = "- On a locked cover the tap asks to unlock first, then opens now playing."
    }
}
