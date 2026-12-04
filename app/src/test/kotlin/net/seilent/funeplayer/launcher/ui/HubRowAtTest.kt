package net.seilent.funeplayer.launcher.ui

import kotlinx.coroutines.runBlocking
import net.seilent.funekit.kit.RowKind
import net.seilent.funekit.kit.Rows
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funekit.fake.FakeSet
import net.seilent.funekit.screens.host.hubRowAt
import net.seilent.funekit.screens.music.HUB_ALBUMS
import net.seilent.funekit.screens.music.hub.HUB_ARTISTS
import net.seilent.funekit.screens.music.hub.rowModel
import net.seilent.funekit.screens.music.sheet.MusicScenes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class HubRowAtTest {
    private val sc = MusicScenes(FakeSet.Demo)
    private val s = sc.pageScale(sc.a105)

    @Test
    fun aWhollyShownArtistRowGivesItsRowAndADividerAPartRowAndTheGridGiveMinusOne() {
        val (m, d) = sc.hub(s, HUB_ARTISTS)
        sc.fill(m, d)
        assertEquals("premise: row 0 is a divider", RowKind.Divider, m.rowModel(HUB_ARTISTS, 0)?.kind)
        assertEquals(-1, hubRowAt(m, d, 0))
        val r = (1 until m.pane.map!!.count).first { m.rowModel(HUB_ARTISTS, it)?.kind == RowKind.Item }
        assertEquals(r, hubRowAt(m, d, r))
        val t = m.pane.track
        t.at(t.topOf(r) + 1)
        sc.fill(m, d)
        assertEquals("premise: the row top sits 1 px above the list top", -1, t.topOf(r) - t.q)
        assertEquals(-1, hubRowAt(m, d, r))
        val (g, gd) = sc.hub(s, HUB_ALBUMS)
        assertEquals("the grid gives no row word", -1, hubRowAt(g, gd, 1))
    }

    @Test
    fun anArtistRowWhoseTitleRunsPastTheRowEdgeGivesMinusOne() {
        val (m, d) = sc.hub(s, HUB_ARTISTS)
        val row = runBlocking {
            val v = sc.fake.library.view()
            val n = v.page(Listing.Artists, 0, 0).total
            val long = v.page(Listing.Artists, 0, n).rows.maxBy { it.title.length }
            m.pane.map!!.rowOfIndex(v.indexOf(Listing.Artists, Kind.Artist, long.id)!!)
        }
        m.pane.track.toRow(row)
        sc.fill(m, d)
        val g = d.geo
        val t = m.pane.track
        val y = g.top + t.topOf(row) - t.q
        assertTrue("premise: the row lies wholly in the list", y >= g.top && y + t.topOf(row + 1) - t.topOf(row) <= g.bottom)
        val model = m.rowModel(HUB_ARTISTS, row)!!
        val ink = d.ink(model)
        assertTrue("premise: the title runs past the row edge", ink.lines.titleX64 / PEN + ink.primary.width > Rows.right(s))
        assertEquals(-1, hubRowAt(m, d, row))
    }

    companion object {
        private const val PEN = 64f
    }
}
