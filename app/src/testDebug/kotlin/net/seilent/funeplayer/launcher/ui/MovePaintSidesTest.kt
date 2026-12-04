package net.seilent.funeplayer.launcher.ui

import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.motion.MoveEnds
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.NpLeave
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.stack.MovePaint
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.npInline
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.HUB_ALBUMS
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.PageModel
import net.seilent.funekit.screens.music.artist.ArtistGeo
import net.seilent.funekit.screens.music.artist.RING_PLAY
import net.seilent.funekit.screens.music.album.AlbumGeo
import net.seilent.funekit.screens.music.hub.HUB_ARTISTS
import net.seilent.funekit.screens.music.hub.HubGeo
import net.seilent.funekit.screens.music.hub.HubModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class MovePaintSidesTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val window = Window(W, H, 35, none, none, none, none, none)
    private val home = scale(window, Nav.None, Surface.Home)
    private val page = scale(window, Nav.None, Surface.Page)
    private var set = FakeSet.Demo
    private val fake by lazy { frozenFake(set) }
    private val music by lazy { MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics) }
    private lateinit var stack: PageStack<Screen>
    private lateinit var paint: MovePaint

    private fun apply() = rule.runOnUiThread { Snapshot.sendApplyNotifications() }

    private fun settle() {
        apply()
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        apply()
        rule.mainClock.advanceTimeBy(FRAME)
    }

    private fun model(sc: Screen.Music): PageModel = requireNotNull(ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[sc.entry])

    private fun pushAndRest(sc: Screen.Music, kind: MoveKind) {
        rule.runOnUiThread {
            stack.push(sc, kind)
            Snapshot.sendApplyNotifications()
        }
        settle()
        var frames = 0
        while (stack.phase != Phase.Rest) {
            rule.mainClock.advanceTimeByFrame()
            apply()
            assertTrue("the push lands", ++frames < MAX_FRAMES)
        }
        assertEquals(Phase.Rest, stack.phase)
        assertEquals(sc, stack.top)
    }

    private fun launcher() {
        val apps = Apps(RuntimeEnvironment.getApplication(), Handler(Looper.getMainLooper()))
        npInline(rule.activity)
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(apps, { null }, home, page, 0, false, {}, music = suspend { music }, onMove = { paint = it }) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }

    private fun hub(pivot: Int): HubModel {
        launcher()
        val sc = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        pushAndRest(sc, MoveKind.T2)
        val m = model(sc) as HubModel
        rule.runOnUiThread { m.select(pivot) }
        settle()
        return m
    }

    private fun waitArt(m: HubModel) {
        val end = System.currentTimeMillis() + ART_WAIT_MS
        while (m.art.values.none { it != null } && System.currentTimeMillis() < end) {
            Thread.sleep(ART_STEP_MS)
            apply()
            rule.mainClock.advanceTimeByFrame()
        }
        assertTrue("premise: the hub holds strip art", m.art.values.any { it != null })
    }

    private fun tap(x: Float, y: Float) {
        rule.onRoot().performTouchInput {
            down(Offset(x, y))
            up()
        }
        apply()
    }

    private fun turnTo(kind: MoveKind): MoveEnds {
        var frames = 0
        while (stack.turn?.kind != kind || stack.phase == Phase.Rest) {
            rule.mainClock.advanceTimeByFrame()
            apply()
            assertTrue("a $kind starts", ++frames < MAX_FRAMES)
        }
        return paint.ctx.ends
    }

    @Test
    fun aT3mFliesTheGridTileToTheAlbumArtAndHidesTheCellWhileItFlies() {
        val m = hub(HUB_ALBUMS)
        val g = HubGeo(page)
        val id = requireNotNull(m.pane.row(m.pane.cell(0, 1))).id
        val cell = g.grid.tileAt(1, g.top)
        tap((cell.x0 + cell.x1) / 2f, (cell.y0 + cell.y1) / 2f)
        val e = turnTo(MoveKind.T3m)
        assertEquals(g.grid.tile.toFloat(), e.tileS0, 0.01f)
        assertEquals((cell.x0 + cell.x1) / 2f, e.tileX0, 0.01f)
        assertEquals((cell.y0 + cell.y1) / 2f, e.tileY0, 0.01f)
        assertEquals(ART_SIDE, e.tileS1, 0.01f)
        assertEquals(ART_X + ART_SIDE / 2f, e.tileX1, 0.01f)
        assertEquals(ART_TOP + ART_SIDE / 2f, e.tileY1, 0.01f)
        assertEquals("the album art at the open geometry", ART_TOP.toInt(), AlbumGeo(page).artRect(0).y0)
        var frames = 0
        while (stack.phase != Phase.Rest) {
            assertEquals("the cell hides on every flight frame", id, m.hidden)
            rule.mainClock.advanceTimeByFrame()
            apply()
            assertTrue(++frames < MAX_FRAMES)
        }
    }

    @Test
    fun anArtistRowTapFliesTheFirstAlbumThumbToRowZeroAndMorphsTheArtistsPivot() {
        val m = hub(HUB_ARTISTS)
        waitArt(m)
        val g = HubGeo(page)
        val r = (1 until m.pane.map!!.count).first { m.pane.row(m.pane.cell(it, 0)) != null }
        tap(TAP_X, g.top + (m.pane.track.topOf(r) + m.pane.track.topOf(r + 1)) / 2f - m.pane.track.q)
        val e = turnTo(MoveKind.T3)
        assertEquals(r, stack.turn?.row)
        assertTrue("the thumb flies", e.thumb)
        assertEquals(ART_SIDE, e.tileS1, 0.01f)
        assertEquals(ROW0_X + ART_SIDE / 2f, e.tileX1, 0.01f)
        assertEquals(ROW0_TOP + ART_SIDE / 2f, e.tileY1, 0.01f)
        assertTrue("the artists pivot morphs into the artists header", e.morph)
        assertEquals("the morph starts at the artists pivot at the strip edge", px(Tok.hubEdge, page.ppu).toFloat(), e.morphX0, PIVOT_X_TOL)
    }

    @Test
    fun anArtistWhoseFirstAlbumHasNoCoverFliesNoThumb() {
        set = FakeSet.Main
        val m = hub(HUB_ARTISTS)
        val row = runBlocking {
            val v = fake.library.view()
            val n = v.page(Listing.Artists, 0, 0).total
            val a = v.page(Listing.Artists, 0, n).rows.first {
                val albums = v.page(Listing.ArtistAlbums(it.id), 0, ALBUMS).rows
                albums.firstOrNull()?.art == null && albums.drop(1).any { a -> a.art != null }
            }
            requireNotNull(m.pane.map).rowOfIndex(requireNotNull(v.indexOf(Listing.Artists, Kind.Artist, a.id)))
        }
        rule.runOnUiThread { m.lists[HUB_ARTISTS].toRow(row) }
        settle()
        waitArt(m)
        val g = HubGeo(page)
        val t = m.pane.track
        tap(TAP_X, g.top + (t.topOf(row) + t.topOf(row + 1)) / 2f - t.q)
        val e = turnTo(MoveKind.T3)
        assertEquals("premise: the row word is there", row, stack.turn?.row)
        assertFalse("the listing's first album has no cover, so nothing flies", e.thumb)
    }

    @Test
    fun anArtistRowWithNoRowWordTapsAtTheScreenCentreAndFliesNoThumb() {
        val m = hub(HUB_ARTISTS)
        val row = runBlocking {
            val v = fake.library.view()
            val n = v.page(Listing.Artists, 0, 0).total
            val long = v.page(Listing.Artists, 0, n).rows.maxBy { it.title.length }
            requireNotNull(m.pane.map).rowOfIndex(requireNotNull(v.indexOf(Listing.Artists, Kind.Artist, long.id)))
        }
        rule.runOnUiThread { m.lists[HUB_ARTISTS].toRow(row) }
        settle()
        val g = HubGeo(page)
        val t = m.pane.track
        tap(TAP_X, g.top + (t.topOf(row) + t.topOf(row + 1)) / 2f - t.q)
        val e = turnTo(MoveKind.T3)
        assertEquals("a clipped title gives no row word", -1, stack.turn?.row)
        assertEquals(H / 2f, e.tapY, 0.01f)
        assertFalse(e.thumb)
    }

    @Test
    fun aT7FromAlbumDetailLeavesWithTheAlbumForm() {
        launcher()
        pushAndRest(Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub)), MoveKind.T2)
        val head = runBlocking { fake.library.view().page(Listing.Albums, 0, 1).rows.first() }
        pushAndRest(Screen.Music(MusicEntry(stack.entry(), MusicPage.Album(head.id), head = head)), MoveKind.T3)
        val g = AlbumGeo(page)
        tap(TAP_X, g.top + g.pitch / 2f)
        val e = turnTo(MoveKind.T7)
        assertEquals(NpLeave.Album, e.npLeave)
    }

    @Test
    fun aT7FromTheArtistPageLeavesWithTheDetailForm() {
        launcher()
        pushAndRest(Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub)), MoveKind.T2)
        val id = runBlocking { fake.library.view().page(Listing.Artists, 0, 1).rows.first().id }
        val sc = Screen.Music(MusicEntry(stack.entry(), MusicPage.Artist(id)))
        pushAndRest(sc, MoveKind.T3)
        assertNotNull(model(sc))
        val g = ArtistGeo(page)
        tap(g.ringCx(RING_PLAY).toFloat(), g.ringCy.toFloat())
        val e = turnTo(MoveKind.T7)
        assertEquals(NpLeave.Detail, e.npLeave)
    }

    companion object {
        private const val PIVOT_X_TOL = 1.5f
        private const val W = 720
        private const val H = 1280
        private const val FRAME = 16L
        private const val SETTLE = 1000L
        private const val MAX_FRAMES = 120
        private const val ART_WAIT_MS = 5000L
        private const val ART_STEP_MS = 10L
        private const val ALBUMS = 20
        private const val TAP_X = 360f
        private const val ART_SIDE = 348f
        private const val ART_X = 48f
        private const val ART_TOP = 372f
        private const val ROW0_X = 60f
        private const val ROW0_TOP = 608f
    }
}
