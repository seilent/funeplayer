package net.seilent.funeplayer.music.sheet

import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.Case
import net.seilent.funekit.Nav
import net.seilent.funekit.Role
import net.seilent.funekit.Roles
import net.seilent.funekit.Surface
import net.seilent.funekit.api.Kind
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.MenuForm
import net.seilent.funekit.kit.Scheme
import net.seilent.funekit.kit.np.NpLayout
import net.seilent.funekit.kit.pen64
import net.seilent.funekit.kit.roleStyle
import net.seilent.funekit.kit.textWidth
import net.seilent.funekit.px64
import net.seilent.funekit.scale
import net.seilent.funekit.screens.music.overlay.sheetWords
import net.seilent.funekit.screens.music.sheet.KNOBS_AT
import net.seilent.funekit.screens.music.sheet.MusicScenes
import net.seilent.funekit.screens.music.sheet.OLD_SONG_ITEMS
import net.seilent.funekit.screens.music.sheet.QueueRig
import net.seilent.funekit.screens.music.sheet.RowSheets
import net.seilent.funekit.screens.music.sheet.goes
import net.seilent.funekit.screens.music.sheet.hubShot
import net.seilent.funekit.screens.music.sheet.menuShot
import net.seilent.funekit.screens.music.sheet.overPage
import net.seilent.funekit.sheet.Dev
import net.seilent.funekit.sheet.Sheet
import net.seilent.funekit.sheet.Tile
import net.seilent.funekit.api.Anchor
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.fake.FakeSet
import net.seilent.funekit.screens.music.HUB_ALBUMS
import net.seilent.funekit.screens.music.hub.HUB_ARTISTS
import net.seilent.funekit.screens.music.hub.HUB_FOLDERS
import net.seilent.funekit.screens.music.hub.HUB_SONGS
import net.seilent.funekit.screens.music.nowplaying.NowPlayingModel
import net.seilent.funekit.screens.music.nowplaying.NpMeasure
import net.seilent.funekit.screens.music.nowplaying.NpShown
import net.seilent.funekit.screens.music.nowplaying.npFrame
import net.seilent.funekit.screens.music.nowplaying.npPage
import net.seilent.funekit.screens.music.nowplaying.npTimes
import net.seilent.funekit.screens.music.overlay.infoLines
import net.seilent.funekit.screens.music.overlay.infoMax64
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

internal const val SONG_PANEL = "funeOS v0.4.5 draws the song sheet with 9 rows (go to artist on the hub), as funeplayer does, so the panel and every page region under it are excluded"

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class SheetSheetTest {
    private val sc = MusicScenes()
    private val boards = listOf(sc.r1, sc.a105)

    init {
        Ink.scheme = Scheme.Dark
    }

    private fun holdTile(dev: Dev, ms: Long): Tile {
        val h = sc.hubShot(dev, HUB_SONGS)
        sc.fill(h.m, h.d)
        val pn = h.m.pane
        val top = h.d.geo.top
        val tr = pn.track
        val y = top + px64(2 * tr.pitch64 + tr.pitch64 / 2, tr.ppu64) - tr.q
        val row = tr.tapRow((y - top).toFloat())
        pn.setFocus(row, 0, HOLD_AT, true)
        pn.press.down(row, HOLD_AT)
        pn.glow.arm(row, HOLD_AT)
        val shot = HOLD_AT + ms
        val long = HOLD_AT + Tok.input_keyHoldMs.toLong()
        val kind = "hold-$ms"
        val note = "as funeOS hold:$ms: SONGS, a down held at (120 u, the pane top + 2 pitches + half a pitch less the offset, $y px) from 2800 on row $row, focused and pressed"
        if (shot < long) {
            val rec = sc.regions(dev, h.s).also {
                it.residual = true
                it.residualWhy = LIST_LOUD
            }
            return sc.tile(FOLDER, dev, kind, h.s, listOf("$note; shot $ms ms after the down"), rec) { with(h) { page(shot, rec) } }
        }
        pn.press.reset()
        pn.glow.off()
        val t = h.target(row)
        val m = sc.menuShot(h.s, MenuForm.Sheet, t.title, sheetWords(t, runBlocking { sc.fake.library.view().pinned(Kind.Song, t.id) }, true, emptyList(), goArtist = sc.goes(t)), long)
        val rec = sc.regions(dev, h.s).also { it.residualWhy = SONG_PANEL }
        return sc.tile(FOLDER, dev, kind, h.s, listOf("$note; at input.keyHoldMs (${long - HOLD_AT} ms) the long press resets the presses and opens the row's song sheet; shot $ms ms after the down", SONG_PANEL), rec) {
            overPage(sc, rec, m, h.s, shot, OLD_SONG_ITEMS, SONG_PANEL) { pr -> with(h) { page(shot, pr) } }
        }
    }

    private fun dialogTile(dev: Dev, phase: String, ms: Long): Tile {
        val h = sc.hubShot(dev, HUB_ARTISTS)
        sc.fill(h.m, h.d)
        require(h.m.target(HUB_ARTISTS, h.m.pane.focus.row, 0) == null) { "the ARTISTS # divider gives a sheet" }
        val shot = DIALOG_AT + ms
        val rec = sc.regions(dev, h.s).also { it.residualWhy = ARTISTS_QUIET }
        return sc.tile(FOLDER, dev, "press-0-dialog-$phase", h.s, listOf("as funeOS press:0:dialog:$phase: ARTISTS on the # divider, where funeOS open_sheet at 2600 gives no sheet (sheet_target refuses a divider), so the down at 3600 finds no menu row; the hub at rest; shot at $shot"), rec) {
            with(h) { page(shot, rec) }
        }
    }

    private class Props(val name: String, val parts: List<String>)

    private val propsScenes = listOf(
        Props("flac", listOf("flac")),
        Props("mp3", listOf("mp3")),
        Props("dsd", listOf("dsd")),
        Props("flac+live+Encore_Sessions_Recorded_Live_In_Osaka+Bonus", listOf("flac", "live", LIVE_DIR, LIVE_SUB)),
    )

    private fun propsTile(ps: MusicScenes, dev: Dev, p: Props, form: String): Tile {
        val h = ps.hubShot(dev, HUB_FOLDERS)
        var at = KNOBS_AT
        for (part in p.parts) {
            h.enter(part, at + SELECT_GAP)
            at += ENTER_GAP
        }
        val row = h.firstSong(at)
        at += ENTER_GAP
        val t = h.target(row)
        val track = requireNotNull(t.track)
        val infoRole = Role(Roles.dialogItem.size, Roles.dialogItem.weight, Case.Mixed, Roles.dialogItem.alpha, Roles.dialogItem.tracking)
        val w = textWidth(infoRole, roleStyle(infoRole, h.s, ps.density, Ink.white), ps.fonts, ps.density, ps.covers, h.s.board.fontHanMinPx)
        val lines = runBlocking { infoLines(requireNotNull(ps.fake.library.view().trackInfo(track)), infoMax64(h.s), { s -> pen64(w(s)) }) }
        val onNp = form == "np"
        if (onNp) runBlocking { ps.fake.player.play(requireNotNull(t.listing), t.generation, t.start, 0L) }
        val open = if (onNp) at + NP_DOWN + Tok.input_keyHoldMs.toLong() else at + INFO_AT
        val steps = if (form == "end") END_STEPS else 0
        val shot = open + (if (form == "end") END_AFTER else 0L) + SHEET_SHOT
        val under = if (onNp) npUnder(ps, dev, at + NP_AFTER, at + NP_DOWN, shot) else null
        val ms = ps.menuShot(h.s, MenuForm.Sheet, t.title, lines.lines, open, readOnly = true, mixedRow = lines.pathRow, steps = steps, stepAt = open + END_AFTER)
        val suffix = if (form.isEmpty()) "" else "-$form"
        val kind = "props-500-${p.name}$suffix"
        val rec = ps.regions(dev, h.s, listOf("sheet.thumb" to TP1_THUMB)).also { it.residualWhy = TP1_QUIET }
        val how = when (form) {
            "np" -> "the song played, now playing opened by PlayDouble 1000 ms later, the title held at (120 u, npTitleY - 8 u) and the track info sheet opened at input.keyHoldMs as the sheet itself"
            "end" -> "the song sheet opened, info picked at +800 (the sheet swapped for the track info sheet), 12 knob steps 600 ms later"
            else -> "the song sheet opened, info picked at +800 (the sheet swapped for the track info sheet)"
        }
        return ps.tile(FOLDER, dev, kind, h.s, listOf("as funeOS props:500:${p.name}${if (form.isEmpty()) "" else ":$form"} with this fixture's folders ${p.parts.joinToString(" / ")}: each entered 400 ms apart from 2600, the first song focused, $how; shot 500 ms after", TP1_QUIET), rec) {
            overPage(ps, rec, ms, h.s, shot, null, null) { pr ->
                if (under != null) under() else with(h) { page(shot, pr) }
            }
        }
    }

    private fun npUnder(ps: MusicScenes, dev: Dev, npOpen: Long, down: Long, shot: Long): DrawScope.() -> Unit {
        val s = scale(dev.window(Nav.None), Nav.None, Surface.NowPlaying)
        val g = NpLayout(s)
        val m = NowPlayingModel()
        val st = ps.fake.player.state.value
        val rows = runBlocking { ps.fake.library.view().page(Listing.Queue, st.index, 1 + g.nextTracks).rows }
        val track = rows.first()
        m.feed(PlayerState(queueSize = st.queueSize, index = st.index, track = track.id, playing = true, anchor = Anchor(0, QueueRig.RATE, 0, false, track.durationMs ?: 0L)))
        m.sync(NpShown.of(rows), npOpen)
        m.resetFocus(npOpen)
        m.touched(down)
        val measure = NpMeasure(g, ps.measurer, ps.fonts, ps.density, ps.covers)
        return {
            npPage(g, npFrame(m, g, shot, false), measure.ink(m.shownAt(shot), false), measure.time(npTimes(g, m, shot, 0L)), null, null, ps.accent, false, false, null)
        }
    }

    @Test
    fun rowSheetScenes() {
        val rows = RowSheets(sc)
        val tiles = boards.flatMap { dev -> rows.hubSheets.map { rows.hubSheet(dev, it, FOLDER) } }
        sc.render.write(Sheet(FOLDER, "rows", listOf("Row sheets on the hub beside funeOS sheet-500-albums, -songs, -genres, -playlists and -folders."), tiles))
        val qp = boards.flatMap { dev -> listOf(rows.qpTile(dev, false, FOLDER), rows.qpTile(dev, true, FOLDER)) }
        sc.render.write(Sheet(FOLDER, "quickplay", listOf("The Quickplay tile sheet beside funeOS sheet-500-qp and -qplong: the panel is excluded, its title and items are text and the Quickplay front under it records no region, so no region gates."), qp))
    }

    @Test
    fun holdAndDialogScenes() {
        val hold = boards.flatMap { dev -> listOf(holdTile(dev, HOLD_EARLY), holdTile(dev, HOLD_LATE)) }
        sc.render.write(Sheet(FOLDER, "hold", listOf("The long press on a SONGS row beside funeOS hold-300 and hold-600."), hold))
        val dialog = boards.flatMap { dev -> listOf("down" to DOWN_MS, "held" to HELD_MS, "up" to UP_MS).map { (phase, ms) -> dialogTile(dev, phase, ms) } }
        sc.render.write(Sheet(FOLDER, "dialog", listOf("ARTISTS with no sheet beside funeOS press-0-dialog-down, -held and -up."), dialog))
    }

    @Test
    fun trackInfoScenes() {
        val ps = MusicScenes(FakeSet.DemoProps)
        val tiles = listOf(ps.r1, ps.a105).flatMap { dev -> propsScenes.flatMap { p -> listOfNotNull(propsTile(ps, dev, p, ""), propsTile(ps, dev, p, "np"), if (p.parts.size > 1) propsTile(ps, dev, p, "end") else null) } }
        ps.render.write(Sheet(FOLDER, "props", listOf("The track info sheet beside funeOS props-500-*."), tiles))
        sc.render.index(FOLDER, listOf(
            "# Row sheets, hold and track info", "",
            "- `$FOLDER/rows.png`: R1 and A105 `sheet-500-albums`, `-songs`, `-genres`, `-playlists`, `-folders`",
            "- `$FOLDER/quickplay.png`: R1 and A105 `sheet-500-qp`, `-qplong`",
            "- `$FOLDER/hold.png`, `dialog.png`: `hold-300`, `-600`, `press-0-dialog-down`, `-held`, `-up`",
            "- `$FOLDER/props.png`: R1 and A105 `props-500-flac`, `-mp3`, `-dsd`, the live folder, each with `-np`, the live folder with `-end`",
            "- every sheet panel is excluded and its lines reported text; where funeOS's sheet has other rows than funeplayer's, every page region meeting either panel is excluded with the reason in its tile",
        ))
    }

    companion object {
        private const val FOLDER = "sheets"
        private const val SHEET_SHOT = 500L
        private const val HOLD_AT = 2800L
        private const val HOLD_EARLY = 300L
        private const val HOLD_LATE = 600L
        private const val DIALOG_AT = 3600L
        private const val DOWN_MS = 50L
        private const val HELD_MS = 150L
        private const val UP_MS = 650L
        private const val SELECT_GAP = 20L
        private const val ENTER_GAP = 400L
        private const val INFO_AT = 800L
        private const val END_AFTER = 600L
        private const val END_STEPS = 12
        private const val NP_AFTER = 1000L
        private const val NP_DOWN = 2400L
        private const val LIVE_DIR = "Evening_Sessions_Recorded_Live_In_Nara"
        private const val LIVE_SUB = "Extra"
        private const val TP1_QUIET = "the track info sheet covers the page; its lines are text, reported"
        private const val TP1_THUMB = "the sheet thumb's length follows the line count, and this fixture's track info lines differ from funeOS's"
        private const val LIST_LOUD = "the pane shows only list rows, every one drawn, besides the chrome and the thumb"
        private const val ARTISTS_QUIET = "the funeOS hub draws its fixture's album covers in the artist row thumb strips, which the regions skip (they show this fixture's art and album counts)"
    }
}
