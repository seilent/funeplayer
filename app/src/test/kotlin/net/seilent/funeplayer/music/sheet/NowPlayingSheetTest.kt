package net.seilent.funeplayer.music.sheet

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.Fonts
import net.seilent.funekit.Nav
import net.seilent.funekit.Roles
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Edges
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.Play
import net.seilent.funekit.kit.Scheme
import net.seilent.funekit.kit.StatusInk
import net.seilent.funekit.kit.StatusState
import net.seilent.funekit.kit.StatusText
import net.seilent.funekit.kit.Toast
import net.seilent.funekit.kit.ToastInk
import net.seilent.funekit.kit.np.NP_RINGS
import net.seilent.funekit.kit.np.NpLayout
import net.seilent.funekit.kit.np.NpRingPlace
import net.seilent.funekit.kit.npStatus
import net.seilent.funekit.kit.penPx
import net.seilent.funekit.kit.roleStyle
import net.seilent.funekit.kit.statusLine
import net.seilent.funekit.kit.toast
import net.seilent.funekit.kit.toastPlace
import net.seilent.funekit.kit.toastSurface
import net.seilent.funekit.kit.word
import net.seilent.funekit.scale
import net.seilent.funekit.screens.music.sheet.MusicScenes
import net.seilent.funekit.sheet.Dev
import net.seilent.funekit.sheet.Kind
import net.seilent.funekit.sheet.Phones
import net.seilent.funekit.sheet.Regions
import net.seilent.funekit.sheet.Sheet
import net.seilent.funekit.sheet.Tile
import net.seilent.funekit.sheet.argb
import net.seilent.funekit.sheet.toast
import net.seilent.funekit.api.Anchor
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.screens.host.FAV_ADDED
import net.seilent.funekit.screens.host.FAV_REMOVED
import net.seilent.funekit.screens.music.nowplaying.NowPlayingModel
import net.seilent.funekit.screens.music.nowplaying.NpMeasure
import net.seilent.funekit.screens.music.nowplaying.NpShown
import net.seilent.funekit.screens.music.nowplaying.PhoneRepeat
import net.seilent.funekit.screens.music.nowplaying.PhoneTrack
import net.seilent.funekit.screens.music.nowplaying.npFrame
import net.seilent.funekit.screens.music.nowplaying.npPage
import net.seilent.funekit.screens.music.nowplaying.npTimes
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class NowPlayingSheetTest {
    private val sc = MusicScenes()
    private val boards = listOf(sc.r1, sc.a105)

    init {
        Ink.scheme = Scheme.Dark
    }

    private class Shot(val dev: Dev, val s: Scale, val g: NpLayout, val m: NowPlayingModel, val at: Long, val open: Long, val end: Long = open) {
        var toast: Toast? = null
    }

    private fun npScale(dev: Dev, nav: Nav): Scale = scale(dev.window(nav), nav, Surface.NowPlaying)

    private fun frameAt(t: Long): Long = (t + FRAME - 1) / FRAME * FRAME

    private fun shot(dev: Dev, album: Int, ms: Long, nav: Nav = Nav.None, place: NpRingPlace = NpRingPlace.AboveBar): Shot = runBlocking {
        val end = KNOBS_AT + album * KNOB + OPEN_AFTER
        val open = KNOBS_AT + album * KNOB + SECOND_SELECT
        val s = npScale(dev, nav)
        val g = NpLayout(s, place)
        val v = sc.fake.library.view()
        val a = v.page(Listing.Albums, album, 1).rows.first()
        val rows = v.page(Listing.AlbumTracks(a.id), 0, 1 + g.nextTracks).rows
        val m = NowPlayingModel()
        val track = rows.first()
        val dur = track.durationMs ?: 0L
        val at = end + ms
        m.feed(PlayerState(queueSize = rows.size, index = 0, track = track.id, playing = true, anchor = Anchor(0, RATE, 0, false, dur)))
        m.sync(NpShown.of(rows), open)
        m.resetFocus(open)
        m.mark = sc.fake.lyrics.lyrics(track.id) != null
        Shot(dev, s, g, m, at, open, end).also { it.settle() }
    }

    private fun Shot.settle() {
        val land = frameAt(open + (Tok.motion_t7AlbEnd + Tok.motion_npDark - Tok.motion_t7PaneInk + s.board.motion_t7PlaneLand).toLong())
        if (at < land) return
        m.touched(land)
        val idle = frameAt(land + NowPlayingModel.IDLE)
        if (at >= idle) m.stepTo(idle)
    }

    private fun status(s: Scale): StatusInk {
        val box = npStatus(s)
        val line = statusLine(s, box)
        val style = roleStyle(Roles.time, s, sc.density, Ink.white, Tok.alpha_full).merge(Fonts.style(Roles.time, line.textPx, sc.density, Roles.time.tracking * s.ppu))
        fun w(t: String) = sc.measurer.word(t, Roles.time, style, sc.fonts, sc.density, null, s.board.fontHanMinPx)
        return StatusInk(StatusState(CLOCK, BATTERY, false, Play.Playing, false, -1, -1), StatusText(w(CLOCK), w("$BATTERY%"), null), line, s, box)
    }

    private fun tile(kind: String, h: Shot, note: String, units: Boolean = false): Tile {
        val rec = sc.regions(h.dev, h.s, if (units) listOf("np.ring" to NAV_KEPT, "np.next" to NAV_KEPT, "funeos." to NAV_KEPT) else emptyList())
        rec.residual = true
        rec.residualWhy = RESIDUAL
        val g = h.g
        val measure = NpMeasure(g, sc.measurer, sc.fonts, sc.density, sc.covers)
        val at = h.at
        val ink = measure.ink(h.m.shownAt(at), false)
        val time = measure.time(npTimes(g, h.m, at, 0L))
        val f = npFrame(h.m, g, at, false)
        val st = status(h.s)
        val art = Edges(g.artX, g.artY, g.artX + g.artSide, g.artY + g.artSide)
        rec.edges("np.art", Kind.Art, art, Ink.tile, 1f, peakOff = ART_PEAK)
        val b = g.bar
        rec.edges("np.bar", Kind.Bar, Edges(b.x0, b.y0, b.x1, b.y1), Ink.white, Tok.npBarTrack)
        val t = h.toast
        val tink = t?.let {
            ToastInk(
                sc.measurer.word(it.artist, Roles.toastArtist, roleStyle(Roles.toastArtist, h.s, sc.density, Ink.white), sc.fonts, sc.density, null, h.s.board.fontHanMinPx),
                sc.measurer.word(it.title, Roles.toastTitle, roleStyle(Roles.toastTitle, h.s, sc.density, Ink.white), sc.fonts, sc.density, null, h.s.board.fontHanMinPx),
            )
        }
        if (units) funeOsRings(h, rec)
        return sc.tile(FOLDER, h.dev, kind, h.s, listOf(note), rec) {
            npPage(g, f, ink, time, null, st, sc.accent, false, false, rec)
            if (t != null && tink != null) {
                toast(t, tink, h.s, at)
                rec.toast("toast", t, tink, h.s, at, h.dev.w)
            }
        }
    }

    private fun funeOsRings(h: Shot, rec: Regions) {
        val u = NpLayout(h.s, NpRingPlace.Units)
        for (i in 0 until NP_RINGS) rec.ring("funeos.ring$i", Offset(u.ringCx(i).toFloat(), u.ringCy.toFloat()), u.ringD.toFloat(), Tok.alpha_mid)
        val next = NpMeasure(u, sc.measurer, sc.fonts, sc.density, sc.covers).ink(h.m.shownAt(h.at), false).next
        next.forEachIndexed { i, w -> rec.word("funeos.next$i", w, penPx(u.nextX64), u.nextBase(i).toFloat(), Roles.npViewNext(h.s.board).alpha) }
    }

    private fun Shot.tapHeart(vararg downs: Long) {
        val place = toastPlace(null, false, true)
        val t = Toast()
        for (down in downs) {
            val up = down + TAP
            m.down(g, Tok.npRingX2, g.ringYU, down)
            m.tap(g, up)
            m.favorite = !m.favorite
            t.show(up, if (m.favorite) FAV_ADDED else FAV_REMOVED, m.shown.title)
            t.frame(place, toastSurface(s, s.navOn), up)
        }
        t.frame(place, toastSurface(s, s.navOn), at)
        toast = t
    }

    @Test
    fun nowPlaying() {
        val tiles = boards.flatMap { dev ->
            val np = shot(dev, 1, SHOT)
            val four = shot(dev, FOUR, SHOT)
            val nav = shot(dev, 1, SHOT, Nav.Buttons)
            listOf(
                tile("np", np, "as funeOS np: the ALBUMS pivot, one knob step, select, select plays the album's first track at position 0, the second select plays the album's first track and opens now playing (play open); shot $SHOT ms after the scene's end, 200 ms after that select"),
                tile("np-1000-4", four, "as funeOS np:1000:4: four knob steps on the ALBUMS pivot; shot $SHOT ms after the scene's end"),
                tile("navbar-np", nav, "as funeOS np:navon with a bar navH tall: the rings above Android's buttons and the coming up lines they clear; funeOS's rings and lines above the bar recorded and excluded", units = true),
            )
        }
        sc.render.write(Sheet(FOLDER, "nowplaying", listOf("Now playing at rest beside funeOS np, np-1000-4 and navbar-np."), tiles))
    }

    @Test
    fun favorites() {
        val tiles = boards.flatMap { dev ->
            val on = shot(dev, 1, SHOT + FAV).also { it.tapHeart(it.end + SHOT) }
            val off = shot(dev, 1, SHOT + OFF + FAV).also { it.tapHeart(it.end + SHOT, it.end + SHOT + OFF) }
            val tap = shot(dev, 1, SHOT + FAV).also { it.tapHeart(it.end + SHOT) }
            listOf(
                tile("fav-500", on, "as funeOS fav:500: a tap on the heart ring (down, up $TAP ms later) $SHOT ms after the scene's end focuses it, toggles the favorite on and shows the top toast added to favorites with the title; shot $FAV ms after the down"),
                tile("fav-500-off", off, "as funeOS fav:500:off: the tap of fav:500, then a second tap $OFF ms later toggles the favorite off and shows the top toast removed from favorites with the title; shot $FAV ms after the second down"),
                tile("fav-500-tap", tap, "as funeOS fav:500:tap: a tap on the heart ring (down, up $TAP ms later) focuses it, toggles the favorite on and shows the top toast added to favorites with the title; shot $FAV ms after the down"),
            )
        }
        sc.render.write(Sheet(FOLDER, "fav", listOf("The heart ring beside funeOS fav-500, fav-500-off and fav-500-tap."), tiles))
    }

    @Test
    fun navBarShorterThanNavHFallback() {
        val dev = Phones.p2160Buttons
        val barTop = dev.h - dev.navBottom(Nav.Buttons)
        val options = listOf(
            Pair("c1", NpRingPlace.AboveBar) to "built: rings above Android's buttons, the coming up lines they clear",
            Pair("a", NpRingPlace.Units) to "not built: as on the units, under Android's buttons",
        )
        val tiles = options.map { (o, words) ->
            val (opt, place) = o
            val h = shot(dev, 1, SHOT, Nav.Buttons, place = place)
            val g = h.g
            val gap = barTop - (g.ringCy - (g.ringD shr 1) + g.ringD)
            val where = if (gap >= 0) "$gap px above Android's buttons" else "${-gap} px over Android's buttons"
            val bmp = sc.draw(dev) {
                drawPage(h, false)
                buttons(dev, barTop)
            }
            sc.render.tile(FOLDER, "${dev.id}-navshort-$opt", dev.label, listOf("($opt) $words (centre ${g.ringCy} px), $where", BUTTONS_LABEL.format(barTop, dev.h)), bmp, emptyList(), h.s.stdPpu, null)
        }
        sc.render.write(Sheet(FOLDER, "navshort", listOf(NAVSHORT_TITLE), tiles))
    }

    @Test
    fun phoneSessionFallback() {
        val tiles = listOf(sc.r1 to Nav.None, sc.a105 to Nav.None, Phones.p2160 to Nav.Gesture).map { (dev, nav) ->
            val h = phoneShot(dev, nav)
            sc.render.tile(FOLDER, "${dev.id}-phone", dev.label, listOf(PHONE_NOTE), sc.draw(dev) { drawPage(h, true) }, emptyList(), h.s.stdPpu, null)
        }
        sc.render.write(Sheet(FOLDER, "phone", listOf(PHONE_TITLE, PHONE_RINGS), tiles))
    }

    @Test
    fun index() {
        sc.render.index(FOLDER, listOf(
            "# Now playing",
            "",
            "- `nowplaying.png`: now playing on the R1 and A105 at rest, four album steps in and with the nav bar, beside funeOS by the gate.",
            "- `fav.png`: the heart ring after a tap and after a second tap four seconds later that turns it off, beside funeOS by the gate.",
            "- `navshort.png`: now playing on a phone with Android's 3 buttons (the flat band at the bottom is where the buttons sit). (c1) moves the rings above the buttons and shows the coming up lines they clear, (a) keeps them where the units put them, under the buttons. (c1) is built.",
            "- `phone.png`: now playing while another app plays (Radio App, no cover). Only play and pause is lit, shuffle and repeat stay dim, and no track count shows.",
        ))
    }

    private fun DrawScope.drawPage(h: Shot, variant: Boolean) {
        val measure = NpMeasure(h.g, sc.measurer, sc.fonts, sc.density, sc.covers)
        val at = h.at
        val ink = measure.ink(h.m.shownAt(at), variant)
        val time = measure.time(npTimes(h.g, h.m, at, 0L))
        val f = npFrame(h.m, h.g, at, false)
        npPage(h.g, f, ink, time, null, status(h.s), sc.accent, false, variant, null)
    }

    private fun DrawScope.buttons(dev: Dev, top: Int) {
        drawRect(Color(argb(Tok.accent_h120, Tok.alpha_full)), Offset(0f, top.toFloat()), Size(dev.w.toFloat(), (dev.h - top).toFloat()))
    }

    private fun phoneShot(dev: Dev, nav: Nav): Shot {
        val s = npScale(dev, nav)
        val g = NpLayout(s)
        val m = NowPlayingModel()
        val open = KNOBS_AT + KNOB + OPEN_AFTER
        val p = PhoneTrack(PHONE_APP, PHONE_TITLE_TEXT, PHONE_ARTIST, PHONE_ALBUM, true, false, PHONE_DURATION, PHONE_POSITION, 0L, 1f, false, PhoneRepeat.Off, 0, 0, null)
        m.feed(p)
        m.sync(NpShown.of(p), open)
        m.resetFocus(open)
        return Shot(dev, s, g, m, open + SHOT, open)
    }

    private companion object {
        const val FOLDER = "nowplaying"
        const val KNOBS_AT = 2600L
        const val KNOB = 120L
        const val OPEN_AFTER = 1400L
        const val SECOND_SELECT = 1200L
        const val FRAME = 16L
        const val TAP = 50L
        const val SHOT = 1000L
        const val FAV = 500L
        const val OFF = 4000L
        const val FOUR = 4
        const val RATE = 48000
        const val CLOCK = "12:00"
        const val BATTERY = 100
        const val ART_PEAK = "the fixture art is a flat placeholder against the funeOS demo cover"
        const val NAVSHORT_TITLE = "Now playing on a phone with Android's 3 buttons: (c1) built, the rings above Android's buttons"
        const val NAV_KEPT = "funeplayer keeps the rings above Android's buttons, funeOS draws them under its on demand nav strip"
        const val BUTTONS_LABEL = "Android's buttons: the flat band, y %d to %d px"
        const val PHONE_TITLE = "When another app plays: only play and pause work here (that app gives no shuffle or repeat)"
        const val PHONE_RINGS = "The first ring is play and pause, lit; shuffle and repeat stay dim and take no tap; no track count shows."
        const val PHONE_NOTE = "Radio App playing, no cover from the app, so the art place shows the Bluetooth sign as on the units"
        const val PHONE_APP = "Radio App"
        const val PHONE_TITLE_TEXT = "Morning Show"
        const val PHONE_ARTIST = "City Radio"
        const val PHONE_ALBUM = "Live"
        const val PHONE_DURATION = 240_000L
        const val PHONE_POSITION = 72_500L
        const val RESIDUAL = "now playing shows only its back ring, art, bar, rings, mark and text lines on the plain ground, so every funeOS mark outside them is a difference"
    }
}
