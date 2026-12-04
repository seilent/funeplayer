package net.seilent.funeplayer.music.sheet

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.api.Listing
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.MenuForm
import net.seilent.funekit.kit.home.HomeGeo
import net.seilent.funekit.kit.home.HomeMenu
import net.seilent.funekit.kit.home.homeInk
import net.seilent.funekit.kit.quickplay.QpData
import net.seilent.funekit.kit.quickplay.QpItem
import net.seilent.funekit.kit.quickplay.QpKind
import net.seilent.funekit.kit.quickplay.QpLayout
import net.seilent.funekit.kit.quickplay.QuickplayState
import net.seilent.funekit.kit.quickplay.qpBoxes
import net.seilent.funekit.kit.quickplay.qpFront
import net.seilent.funekit.kit.quickplay.qpInk
import net.seilent.funekit.kit.quickplay.qpMenu
import net.seilent.funekit.kit.quickplay.qpTiles
import net.seilent.funekit.kit.touch.Kind as TouchKind
import net.seilent.funekit.kit.touch.ListTouch
import net.seilent.funekit.scale
import net.seilent.funekit.screens.music.overlay.SheetKind
import net.seilent.funekit.screens.music.overlay.SheetTarget
import net.seilent.funekit.screens.music.overlay.sheetItems
import net.seilent.funekit.screens.music.sheet.RowSheets
import net.seilent.funekit.screens.music.sheet.RowSheets.Companion.SHEET_SHOT
import net.seilent.funekit.screens.music.sheet.menuShot
import net.seilent.funekit.screens.music.sheet.overPage
import net.seilent.funekit.sheet.Dev
import net.seilent.funekit.sheet.Tile
import net.seilent.funekit.screens.host.ApiQuickplay
import net.seilent.funekit.screens.host.api
import net.seilent.funeplayer.launcher.ui.homeKeys
import net.seilent.funeplayer.launcher.ui.homeSub
import kotlin.coroutines.EmptyCoroutineContext

private const val QP_OPEN = 1800L
private const val LONG_BYTES = 40
private const val QP_SAME = "funeOS v0.4.5 draws the Quickplay tile sheet {pin to quickplay or unpin, play next, add to now playing}, as funeplayer builds it"
private const val QP_QUIET = "the sheet panel is excluded, so the residual pass has no window for the funeOS sheet's ink"
const val I1_GENRE = "v0.4.4 draws {play, play next, add to now playing, add to playlist}, as funeplayer"
const val I1_QP = "v0.4.5 draws {unpin, play next, add to now playing}, as funeplayer"

private fun RowSheets.gray(side: Int): ImageBitmap {
    val img = ImageBitmap(side, side)
    CanvasDrawScope().draw(sc.density, LayoutDirection.Ltr, Canvas(img), Size(side.toFloat(), side.toFloat())) { drawRect(Ink.tile) }
    return img
}

private fun RowSheets.longPins(): List<QpItem> = runBlocking {
    val v = sc.fake.library.view()
    val artists = v.page(Listing.Artists, 0, v.page(Listing.Artists, 0, 0).total).rows
    val songs = v.page(Listing.Songs, 0, v.page(Listing.Songs, 0, 0).total).rows
    artists.filter { it.title.toByteArray().size > LONG_BYTES }.map { QpItem(QpKind.Artist, it.id, it.title, it.art) } +
        songs.filter { it.title.toByteArray().size > LONG_BYTES }.map { QpItem(QpKind.Song, it.id, it.title, it.art) }
}

fun RowSheets.qpTile(dev: Dev, long: Boolean, folder: String, paired: Boolean = true): Tile {
    val hs = scale(dev.window(Nav.None), Nav.None, Surface.Home)
    val s = sc.pageScale(dev)
    val full = runBlocking { ApiQuickplay(sc.fake.library, sc.fake.player, sc.fake.quickplay).load(Tok.quickplay_tiles.toInt()) }.copy(playing = null)
    val data: QpData = if (long) full.copy(pins = longPins(), history = emptyList()) else full
    val keys = homeKeys(false)
    val ink = homeInk(sc.measurer, sc.fonts, hs, sc.density, keys, homeSub(""))
    val geo = HomeGeo(hs, keys.size)
    val menu = HomeMenu(keys.size)
    val qink = qpInk(sc.measurer, sc.fonts, hs, sc.density)
    val l = QpLayout(hs, qpTiles(data), qink.hint.size)
    val boxes = qpBoxes(sc.measurer, sc.fonts, l, sc.density, sc.covers)
    val st = QuickplayState().also { it.data = data }
    for (i in 0 until l.count) {
        val side = l.rect(i, 0L).w
        l.tiles[i].item.art?.let { st.putArt(it, side, gray(side)) }
    }
    st.focus = 0
    val touch = ListTouch(TouchKind.Quickplay, LazyListState(0, 0), hs, CoroutineScope(EmptyCoroutineContext))
    val q = l.tiles[0].item
    val listing = when (q.kind) {
        QpKind.Album -> Listing.AlbumTracks(q.id)
        QpKind.Artist -> Listing.ArtistTracks(q.id)
        else -> null
    }
    val t = SheetTarget(SheetKind.Tile, q.title, listing, sc.fake.library.generation.value, track = if (q.kind == QpKind.Song) q.id else null, pin = q.kind.api(), id = q.id)
    val ms = sc.menuShot(s, MenuForm.Sheet, t.title, sheetItems(t, true), QP_OPEN)
    val shot = QP_OPEN + SHEET_SHOT
    val kind = if (long) "sheet-500-qplong" else "sheet-500-qp"
    val rec = if (paired) sc.regions(dev, s).also { it.residualWhy = QP_QUIET } else null
    val seed = if (long) "long (every artist and song whose name passes 40 bytes pinned, no plays, main.cpp seed)" else "full"
    return sc.tile(folder, dev, kind, s, listOf("as funeOS sheet:500:${if (long) "qplong" else "qp"}: the $seed seed, Quickplay panned in front by the peek tap at 1000, the sheet of tile 0, the first pin, opened at 1800; shot 500 ms after the open", QP_SAME), rec) {
        overPage(sc, rec, ms, s, shot, null, null) { _ ->
            qpMenu(ink, menu, geo, 1f, false, shot, 0f)
            qpFront(l, qink, st, boxes, touch, st.look(l, shot))
        }
    }
}
