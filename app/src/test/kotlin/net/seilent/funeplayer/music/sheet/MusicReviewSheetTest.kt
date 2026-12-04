package net.seilent.funeplayer.music.sheet

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.Case
import net.seilent.funekit.Nav
import net.seilent.funekit.Role
import net.seilent.funekit.Roles
import net.seilent.funekit.Scale
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.MenuForm
import net.seilent.funekit.kit.Scheme
import net.seilent.funekit.kit.pen64
import net.seilent.funekit.kit.roleStyle
import net.seilent.funekit.kit.textWidth
import net.seilent.funekit.screens.music.sheet.KNOBS_AT
import net.seilent.funekit.screens.music.sheet.MusicScenes
import net.seilent.funekit.screens.music.sheet.QueueRig
import net.seilent.funekit.screens.music.sheet.RowSheets
import net.seilent.funekit.screens.music.sheet.hubShot
import net.seilent.funekit.screens.music.sheet.menuShot
import net.seilent.funekit.screens.music.sheet.overPage
import net.seilent.funekit.screens.music.sheet.sceneToast
import net.seilent.funekit.sheet.Dev
import net.seilent.funekit.sheet.Phones
import net.seilent.funekit.sheet.Sheet
import net.seilent.funekit.sheet.Tile
import net.seilent.funekit.fake.FakeSet
import net.seilent.funekit.screens.music.hub.HUB_FOLDERS
import net.seilent.funekit.screens.music.hub.HUB_GENRES
import net.seilent.funekit.screens.music.hub.HUB_PLAYLISTS
import net.seilent.funekit.screens.music.hub.HUB_SONGS
import net.seilent.funekit.screens.music.overlay.DELETE_ASK
import net.seilent.funekit.screens.music.overlay.DELETE_PLAYLIST
import net.seilent.funekit.screens.music.overlay.KEEP_PLAYLIST
import net.seilent.funekit.screens.music.overlay.infoLines
import net.seilent.funekit.screens.music.overlay.infoMax64
import net.seilent.funekit.screens.music.overlay.sheetItems
import net.seilent.funeplayer.launcher.ui.NO_WRITE
import net.seilent.funeplayer.launcher.ui.NO_WRITE_HINT
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class MusicReviewSheetTest {
    private val sc = MusicScenes()
    private val rows = RowSheets(sc)

    init {
        Ink.scheme = Scheme.Dark
    }

    private fun funeOs(dev: Dev, kind: String, why: String): Tile? {
        val root = System.getenv(REF_ENV) ?: return null
        val board = sc.boards[dev] ?: return null
        val dir = File(root)
        val f = File(dir, "$board/$kind.png").takeIf { it.exists() } ?: return null
        val bmp = BitmapFactory.decodeFile(f.path) ?: return null
        val label = "funeOS ${dir.name}"
        return sc.render.tile(FOLDER, "funeos-${dir.name.removePrefix(REF_PREFIX)}-$board-$kind", label, listOf("funeOS shot `${dir.name}/$board/$kind`", why), bmp, emptyList(), sc.pageScale(dev).stdPpu)
    }

    private fun page(dev: Dev, id: String, s: Scale, note: String, block: DrawScope.() -> Unit): Tile =
        sc.render.tile(FOLDER, "${dev.id}-$id", "funeplayer ${dev.label}", listOf(sc.render.facts(dev, s.nav, s), note), sc.draw(dev, block), emptyList(), s.stdPpu)

    private fun confirm(dev: Dev): Tile {
        val h = sc.hubShot(dev, HUB_PLAYLISTS)
        sc.fill(h.m, h.d)
        val pn = h.m.pane
        val row = (0 until requireNotNull(pn.map).count).first { r -> h.m.target(HUB_PLAYLISTS, r, 0)?.writable == true }
        pn.setFocus(row, 0, KNOBS_AT, false)
        val t = h.target(row)
        require(DELETE_PLAYLIST in sheetItems(t, false)) { "the writable playlist ${t.title} offers no delete playlist" }
        val ms = sc.menuShot(h.s, MenuForm.Dlg, DELETE_ASK, listOf(DELETE_PLAYLIST, KEEP_PLAYLIST), KNOBS_AT, confirm = true)
        ms.menu.focus.set(1, 2, KNOBS_AT, false)
        val shot = KNOBS_AT + SHOT
        return page(dev, "delete-playlist", h.s, "the delete playlist? confirm from the sheet of the writable playlist ${t.title} on PLAYLISTS: delete playlist and keep playlist, the focus on keep playlist (open_dialog(..., 1)); a tap whose down came at or before the rise end does nothing") {
            overPage(sc, null, ms, h.s, shot, null, null) { _ -> with(h) { page(shot, null) } }
        }
    }

    private fun tallInfo(dev: Dev): Tile {
        val ps = MusicScenes(FakeSet.DemoProps)
        val h = ps.hubShot(dev, HUB_FOLDERS)
        h.enter(FLAC, KNOBS_AT)
        val row = h.firstSong(KNOBS_AT)
        val t = h.target(row)
        val role = Role(Roles.dialogItem.size, Roles.dialogItem.weight, Case.Mixed, Roles.dialogItem.alpha, Roles.dialogItem.tracking)
        val w = textWidth(role, roleStyle(role, h.s, ps.density, Ink.white), ps.fonts, ps.density, ps.covers, h.s.board.fontHanMinPx)
        val lines = runBlocking { infoLines(requireNotNull(ps.fake.library.view().trackInfo(requireNotNull(t.track))), infoMax64(h.s), { x -> pen64(w(x)) }) }
        val ms = ps.menuShot(h.s, MenuForm.Sheet, t.title, lines.lines, KNOBS_AT, readOnly = true, mixedRow = lines.pathRow, steps = DRAG_ROWS)
        val shot = KNOBS_AT + SHOT
        return page(dev, "info-dragged", h.s, "the track info sheet of the first flac song, taller than the panel, dragged up by $DRAG_ROWS whole rows (Menu.scrollTo(first0 + (y0 - y) / pitch)), its thumb held") {
            overPage(ps, null, ms, h.s, shot, null, null) { _ -> with(h) { page(shot, null) } }
        }
    }

    private fun phone(): List<Tile> {
        val dev = Phones.p2160ButtonsPage
        val r = QueueRig(sc, dev, Nav.Buttons)
        r.run(QueueRig.TAP_UP + REST, listOf(QueueRig.TAP_UP to { r.push(QueueRig.TAP_UP) }))
        val queue = page(dev, "queue", r.s, "the queue on the page base with Android's 3 buttons: the rows end at the bar top") { with(r) { world(r.t, null) } }
        val h = sc.hubShot(dev, HUB_SONGS, Nav.Buttons)
        h.knobs(SONG_ROW, KNOBS_AT)
        val t = h.target(h.m.pane.focus.row)
        val ms = sc.menuShot(h.s, MenuForm.Sheet, t.title, h.items(t), KNOBS_AT)
        val shot = KNOBS_AT + SHOT
        val sheet = page(dev, "song-sheet", h.s, "a song sheet on the page base with Android's 3 buttons: the panel ends at the bar top") {
            overPage(sc, null, ms, h.s, shot, null, null) { _ -> with(h) { page(shot, null) } }
        }
        return listOf(queue, sheet)
    }

    private fun noWrite(dev: Dev): Tile {
        val h = sc.hubShot(dev, HUB_SONGS)
        sc.fill(h.m, h.d)
        val st = sc.sceneToast(NO_WRITE, NO_WRITE_HINT, h.s, KNOBS_AT, false)
        val shot = KNOBS_AT + SHOT
        return page(dev, "delete-toast-nowrite", h.s, "a song delete refused on a folder added with no write grant: the toast's line is no write access and its second line the way to add the folder again; shot $SHOT ms after the toast") {
            with(h) { page(shot, null) }
            sceneToast(st, h.s, shot, null)
        }
    }

    @Test
    fun musicReviewSheets() {
        sc.render.write(Sheet(FOLDER, "confirm", listOf("The delete playlist? confirm on R1 and A105."), listOf(sc.r1, sc.a105).map { confirm(it) }))
        sc.render.write(Sheet(FOLDER, "delete-toast", listOf("The no write access toast of a refused song delete on R1 and A105."), listOf(sc.r1, sc.a105).map { noWrite(it) }))
        sc.render.write(Sheet(FOLDER, "info", listOf("A tall track info sheet dragged by whole rows on R1 and A105."), listOf(sc.r1, sc.a105).map { tallInfo(it) }))
        sc.render.write(Sheet(FOLDER, "phone", listOf("The queue and a song sheet on the 1080 x 2160 page base with Android's 3 buttons."), phone()))
        val fs1 = rows.hubSheets.filter { it.pivot != HUB_GENRES }.flatMap { hs ->
            listOfNotNull(rows.hubSheet(sc.a105, hs, FOLDER, false), funeOs(sc.a105, hs.kind, hs.why))
        }
        sc.render.write(Sheet(FOLDER, "f-s1", listOf("The album, song, FAVORITES and folder sheets with add to playlist, go to album and open playlist, each beside the funeOS shot of the run's `$REF_ENV` set."), fs1))
        val i1 = listOf(sc.r1, sc.a105).flatMap { dev ->
            listOf(false, true).flatMap { long ->
                val kind = if (long) "sheet-500-qplong" else "sheet-500-qp"
                listOfNotNull(rows.qpTile(dev, long, FOLDER, false), funeOs(dev, kind, I1_QP))
            } + listOfNotNull(rows.hubSheet(dev, rows.hubSheets.first { it.pivot == HUB_GENRES }, FOLDER, false), funeOs(dev, GENRES, I1_GENRE))
        }
        sc.render.write(Sheet(FOLDER, "i1", listOf("The Quickplay and genre sheets: funeplayer beside the funeOS shot of the run's `$REF_ENV` set."), i1))
        sc.render.index(FOLDER, listOf(
            "# Queue, row sheets and track info, review", "",
            "Unpaired, no regions; the funeOS shots sit beside the tiles when the run has `$REF_ENV`.", "",
            "- `confirm.png`: the delete playlist? confirm, delete playlist and keep playlist with the focus on keep playlist",
            "- `delete-toast.png`: the no write access toast of a song delete refused on a folder with no write grant",
            "- `info.png`: a track info sheet taller than the panel, dragged up by $DRAG_ROWS rows",
            "- `phone.png`: the queue and a song sheet on the 1080 x 2160 page base with Android's 3 buttons",
            "- `f-s1.png`: the album, song, FAVORITES and folder sheets with add to playlist, go to album and open playlist, beside the funeOS shot of the run's `$REF_ENV` set",
            "- `i1.png`: sheet-500-qp, -qplong and -genres on R1 and A105, each beside the funeOS shot of the run's `$REF_ENV` set",
        ))
    }

    companion object {
        private const val FOLDER = "musics5"
        private const val REF_ENV = "FUNEOS_REF"
        private const val REF_PREFIX = "funeos-ref-"
        private const val GENRES = "sheet-500-genres"
        private const val FLAC = "flac"
        private const val SHOT = 500L
        private const val REST = 1500L
        private const val DRAG_ROWS = 2
        private const val SONG_ROW = 3
    }
}
