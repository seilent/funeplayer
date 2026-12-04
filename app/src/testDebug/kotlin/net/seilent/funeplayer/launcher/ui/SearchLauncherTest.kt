package net.seilent.funeplayer.launcher.ui

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.kept
import net.seilent.funekit.kit.Jump
import net.seilent.funekit.kit.JumpCells
import net.seilent.funekit.kit.motion.MoveEnds
import net.seilent.funekit.kit.motion.MoveForms
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.stack.PageKind
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.scale
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.npInline
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.PageModels
import net.seilent.funekit.screens.music.hub.HubGeo
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funekit.screens.music.hub.SEARCH_ALBUMS
import net.seilent.funekit.screens.music.hub.SEARCH_ARTISTS
import net.seilent.funekit.screens.music.hub.SEARCH_SONGS
import net.seilent.funekit.screens.music.hub.hubPicked
import net.seilent.funekit.screens.music.overlay.SheetKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import kotlin.math.max
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class SearchLauncherTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val context: Application = RuntimeEnvironment.getApplication()
    private val none = Insets(0, 0, 0, 0)
    private val window = Window(W, H, SDK, none, none, none, none, none)
    private val home = scale(window, Nav.None, Surface.Home)
    private val page = scale(window, Nav.None, Surface.Page)
    private val grid = page.kept()
    private val geo = HubGeo(page)
    private val fake = frozenFake(FakeSet.Demo)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
    private lateinit var stack: PageStack<Screen>

    private fun apply() = rule.runOnUiThread { Snapshot.sendApplyNotifications() }

    private fun sync() {
        if (rule.mainClock.currentTime < SystemClock.uptimeMillis()) rule.mainClock.advanceTimeBy(SystemClock.uptimeMillis() - rule.mainClock.currentTime)
        val d = rule.mainClock.currentTime - SystemClock.uptimeMillis()
        if (d > 0) ShadowSystemClock.advanceBy(Duration.ofMillis(d))
    }

    private fun settle() {
        apply()
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        apply()
        rule.mainClock.advanceTimeByFrame()
        sync()
    }

    private fun frame() {
        apply()
        rule.mainClock.advanceTimeByFrame()
        sync()
    }

    private fun rest() {
        var frames = 0
        while (stack.phase != Phase.Rest || stack.moving) {
            frame()
            assertTrue("the stack comes to rest", ++frames < MAX_FRAMES)
        }
        settle()
    }

    private fun models(): PageModels = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages

    private fun hubOf(sc: Screen?): HubModel = models()[(sc as Screen.Music).entry] as HubModel

    private fun launcher() {
        installApps(context, APPS)
        val apps = Apps(context, Handler(Looper.getMainLooper()))
        npInline(rule.activity)
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(apps, { null }, home, page, 0, false, {}, music = suspend { music }) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        settle()
    }

    private fun tap(x: Float, y: Float) {
        sync()
        rule.onRoot().performTouchInput {
            down(Offset(x, y))
            up()
        }
        apply()
    }

    private fun hub(): Screen.Music {
        launcher()
        val sc = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        rule.runOnUiThread { stack.push(sc, MoveKind.T2) }
        rest()
        return sc
    }

    private fun rowY(m: HubModel, r: Int): Float {
        val t = m.pane.track
        return geo.top + t.topOf(r) - t.q + (t.topOf(r + 1) - t.topOf(r)) / 2f
    }

    private fun cellOf(m: HubModel, kind: SheetKind): Pair<Int, Int> {
        val map = requireNotNull(m.pane.map)
        for (r in 0 until map.count) for (c in 0 until map.cells(r)) if (m.target(m.pivot, r, c)?.kind == kind) return r to c
        throw AssertionError("premise: the pane holds a $kind cell")
    }

    private fun openGridAt(x: Float, y: Float) {
        tap(x, y)
        settle()
        assertEquals("premise: the jump grid is up", OverKind.Jump, stack.overlay?.kind)
        assertTrue("premise: the grid has settled", stack.jumpSettled)
    }

    private fun openHubGrid() {
        val g = geo.grid
        openGridAt((g.x(0) + g.tile / 2).toFloat(), geo.top + g.tile / 2f)
    }

    private fun tile() {
        val (x, y) = tileAt()
        tap(x, y)
    }

    private fun tileAt(): Pair<Float, Float> {
        sync()
        rule.onRoot().performTouchInput {
            down(Offset(W / 2f, H - DRAG_FROM))
            repeat(DRAG_STEPS) { moveBy(Offset(0f, -DRAG_STEP)) }
            up()
        }
        settle()
        val off = max(0f, Jump.content() - grid.stdContentBottom)
        assertTrue("premise: the grid scrolls", off > 0f)
        val c = JumpCells(grid).at(Jump.slotOf(Jump.SEARCH), off)
        assertTrue("premise: the search tile lies on the screen", c.y0 >= 0 && c.y1 <= px(grid.stdContentBottom))
        return (c.x0 + c.x1) / 2f to (c.y0 + c.y1) / 2f
    }

    private fun px(u: Float): Int = (u * grid.stdPpu).roundToInt()

    private fun searchFromHub(): Screen.Music {
        hub()
        openHubGrid()
        tile()
        rest()
        val sc = stack.top as Screen.Music
        assertTrue("premise: the search page is on top", sc.page is MusicPage.Search)
        return sc
    }

    private fun done(text: String) {
        rule.onNode(hasSetTextAction()).performTextReplacement(text)
        rule.onNode(hasSetTextAction()).performImeAction()
        settle()
        settle()
    }

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        apply()
    }

    @Test
    fun theTileOnTheHubCutsTheGridAndPushesSearchWithT3InItsFrameAndTheFieldOpensAtTheLand() {
        hub()
        openHubGrid()
        val o = requireNotNull(stack.overlay)
        tile()
        var frames = 0
        while (stack.turn == null) {
            frame()
            assertTrue("the tile pushes in its frame", ++frames <= TILE_FRAMES)
        }
        assertEquals(MoveKind.T3, stack.turn?.kind)
        assertNull("the grid is gone in the push's frame", stack.overlay)
        assertFalse("the grid took no close motion", o.closing)
        assertTrue((stack.turn?.to as Screen.Music).page is MusicPage.Search)
        rest()
        val m = hubOf(stack.top)
        assertTrue("the field opens at the land", m.search?.open == true)
    }

    @Test
    fun afterATileCutTheGridsNextOpenStartsAtItsFocusWithNoScrollCarried() {
        val sc = hub()
        openHubGrid()
        val g = hubOf(sc).jump
        val (x, y) = tileAt()
        rule.runOnUiThread {
            var steps = 0
            while (g.target == g.offset && steps++ < LETTERS) g.step(-1, SystemClock.uptimeMillis())
        }
        assertTrue("premise: a scroll is asked when the tile is tapped", g.target != g.offset)
        tap(x, y)
        rest()
        assertTrue("premise: the tile pushed search", (stack.top as Screen.Music).page is MusicPage.Search)
        back()
        rest()
        assertEquals("premise: back on the hub", sc, stack.top)
        assertTrue("premise: the albums grid starts with #", hubOf(sc).pane.map?.has(0) == true)
        openHubGrid()
        assertEquals("the grid opens on the tapped letter", 0, g.focus)
        assertEquals("no scroll carried over the cut", g.offsetFor(g.focus, 0f), g.offset, 0f)
        assertEquals(g.offset, g.target, 0f)
    }

    @Test
    fun theTileOnASearchTopDropsTheGridAndOpensTheFieldWithNoPush() {
        val sc = searchFromHub()
        done(NAME)
        val m = hubOf(sc)
        assertEquals("premise: the landing is on artists", SEARCH_ARTISTS, m.pivot)
        assertFalse("premise: the field closed at done", m.search!!.open)
        openGridAt(W / 2f, rowY(m, 1))
        val o = requireNotNull(stack.overlay)
        val pages = stack.pages.size
        tile()
        frame()
        frame()
        assertNull("the grid is gone the frame after the tile", stack.overlay)
        assertFalse("the grid took no close motion", o.closing)
        rest()
        assertEquals("no second search entry", pages, stack.pages.size)
        assertEquals(sc, stack.top)
        assertTrue("the field opens", m.search!!.open)
    }

    @Test
    fun theTileOnTheDrawerPushesNothing() {
        launcher()
        rule.runOnUiThread { stack.push(Screen.Drawer, MoveKind.T2) }
        rest()
        val d = DrawerGeo(page)
        openGridAt(W / 2f, d.top + d.pitch / 2f)
        tile()
        rest()
        assertEquals("the drawer stays on top", Screen.Drawer, stack.top)
        assertNull(stack.overlay)
    }

    @Test
    fun doneLandsOnTheFirstPivotWithHits() {
        val sc = searchFromHub()
        done(ALBUM_ONLY)
        val m = hubOf(sc)
        assertEquals(ALBUM_ONLY, m.committed())
        assertEquals("the landing takes the first pivot with hits", SEARCH_ALBUMS, m.pivot)
        assertEquals(0, m.pane.focus.row)
    }

    @Test
    fun aReopenWhoseKeptQueryHasNoArtistHitsOpensOnArtistsWithNoLanding() {
        searchFromHub()
        done(ALBUM_ONLY)
        back()
        rest()
        assertTrue("premise: the search page popped", (stack.top as Screen.Music).page == MusicPage.Hub)
        openHubGrid()
        tile()
        rest()
        val m = hubOf(stack.top)
        assertEquals(MusicPage.Search(ALBUM_ONLY), (stack.top as Screen.Music).page)
        assertEquals("an open never lands", SEARCH_ARTISTS, m.pivot)
        assertEquals("no artists found", m.found(SEARCH_ARTISTS))
        val albums = runBlocking { fake.library.view().page(Listing.Search(ALBUM_ONLY, Kind.Album), 0, 0).total }
        assertTrue("premise: the query finds albums, $albums", albums > 0)
    }

    @Test
    fun typedThenClosedOnAFirstOpenPopsWithT4() {
        val sc = searchFromHub()
        rule.onNode(hasSetTextAction()).performTextReplacement(NAME)
        settle()
        val q = requireNotNull(hubOf(sc).search)
        assertTrue("premise: the field is open with the typed text", q.open && q.text == NAME)
        back()
        rest()
        assertFalse("the field's back closed it", q.open)
        assertEquals("the field's back took the committed query", "", q.text)
        assertEquals(MoveKind.T4, stack.move.kind)
        assertFalse(sc in stack.pages)
    }

    @Test
    fun typedThenClosedAfterADoneKeepsThePageItsResultsAndRowZero() {
        val sc = searchFromHub()
        done(NAME)
        val m = hubOf(sc)
        tap(W / 2f, rowY(m, 0))
        settle()
        assertTrue("premise: row 0 opens the field", m.search!!.open)
        rule.onNode(hasSetTextAction()).performTextReplacement(EMPTY_QUERY)
        settle()
        back()
        rest()
        assertEquals(sc, stack.top)
        assertFalse(m.search!!.open)
        assertEquals(NAME, m.committed())
        assertEquals(NAME, m.queryText())
        assertTrue(m.hits(SEARCH_ARTISTS) > 0)
    }

    @Test
    fun anArtistRowPushesTheArtistPageWithT3() {
        val sc = searchFromHub()
        done(NAME)
        val m = hubOf(sc)
        val (r, _) = cellOf(m, SheetKind.Artist)
        tap(W / 2f, rowY(m, r))
        var frames = 0
        while (stack.turn == null) {
            frame()
            assertTrue(++frames < MAX_FRAMES)
        }
        assertEquals(MoveKind.T3, stack.turn?.kind)
        assertTrue((stack.turn?.to as Screen.Music).page is MusicPage.Artist)
    }

    @Test
    fun anAlbumsCellUnderTheClipTopPushesT3m() {
        val sc = searchFromHub()
        done(NAME)
        val m = hubOf(sc)
        rule.runOnUiThread { m.select(SEARCH_ALBUMS) }
        settle()
        val (r, c) = cellOf(m, SheetKind.Album)
        val g = geo.grid
        tap((g.x(c) + g.tile / 2).toFloat(), geo.top + m.pane.track.topOf(r) - m.pane.track.q + g.tile / 2f)
        var frames = 0
        while (stack.turn == null) {
            frame()
            assertTrue(++frames < MAX_FRAMES)
        }
        assertEquals(MoveKind.T3m, stack.turn?.kind)
    }

    @Test
    fun aJumpLetterPickOnSearchAlbumsScrollsInPlace() {
        val sc = searchFromHub()
        done(MANY_LETTERS)
        val m = hubOf(sc)
        rule.runOnUiThread { m.select(SEARCH_ALBUMS) }
        settle()
        val g = geo.grid
        openGridAt((g.x(0) + g.tile / 2).toFloat(), geo.top + m.pane.track.topOf(1) - m.pane.track.q + g.tile / 2f)
        val map = requireNotNull(m.pane.map)
        val letter = (0 until LETTERS).last { map.has(it) }
        assertTrue("premise: the pick is away from the focus the open left", map.rowOf(letter) != m.pane.focus.row)
        val pages = stack.pages.size
        rule.runOnUiThread {
            hubPicked(m, letter, SystemClock.uptimeMillis())
            stack.close()
        }
        rest()
        assertEquals("the pick pushes nothing", pages, stack.pages.size)
        assertEquals(sc, stack.top)
        assertEquals("the pick focuses its letter", map.rowOf(letter), m.pane.focus.row)
    }

    @Test
    fun aSongPlaysTheSearchSongsListingFromItsIndexWithTheFieldClosedFirst() {
        val sc = searchFromHub()
        done(NAME)
        val m = hubOf(sc)
        rule.runOnUiThread { m.select(SEARCH_SONGS) }
        settle()
        tap(W / 2f, rowY(m, 0))
        settle()
        assertTrue("premise: the field is open", m.search!!.open)
        val (r, c) = cellOf(m, SheetKind.Song)
        val t = requireNotNull(m.target(SEARCH_SONGS, r, c))
        tap(W / 2f, rowY(m, r))
        assertFalse("the down closes the field before the play", m.search!!.open)
        rest()
        val st = fake.player.state.value
        val hits = runBlocking { fake.library.view().page(Listing.Search(NAME, Kind.Song), 0, 0).total }
        assertEquals("a search play plays the search's songs listing", Listing.Search(NAME, Kind.Song), st.origin)
        assertEquals("the queue is the hit songs", hits, st.queueSize)
        assertEquals(t.track, st.track)
    }

    @Test
    fun backWithTheFieldClosedPopsWithT4() {
        val sc = searchFromHub()
        done(NAME)
        back()
        rest()
        assertEquals(MoveKind.T4, stack.move.kind)
        assertFalse(sc in stack.pages)
    }

    @Test
    fun aRestoreAfterADoneTakesTheDoneQueryAndPivotWithTheFieldClosed() {
        val sc = searchFromHub()
        done(ALBUM_ONLY)
        assertEquals("premise: the pushed query differs", MusicPage.Search(""), sc.page)
        val m0 = hubOf(sc)
        tap(W / 2f, rowY(m0, 0))
        settle()
        rule.onNode(hasSetTextAction()).performTextReplacement(NAME)
        settle()
        assertTrue("premise: the field is open with typed text at the save", m0.search!!.open && m0.search!!.text == NAME)
        val bundle = rule.runOnIdle { with(StackSaver) { SaverScope { true }.save(StackKeep(savedStack(stack, models()))) } }
        rule.runOnIdle { rule.activity.viewModelStore.clear() }
        val fresh = rule.runOnIdle { models() }
        val back = PageStack<Screen>(MoveForms(), { PageKind.Plain }) { MoveEnds() }
        rule.runOnIdle { restoreStack(back, requireNotNull(StackSaver.restore(requireNotNull(bundle))).restored, fresh) {} }
        val m = fresh[sc.entry] as HubModel
        assertEquals(ALBUM_ONLY, m.committed())
        assertEquals(SEARCH_ALBUMS, m.pivot)
        assertFalse("the field is closed at a restore", m.search!!.open)
        assertEquals("the typed text is not restored", ALBUM_ONLY, m.search!!.text)
        assertEquals("the next tile takes the restored query", ALBUM_ONLY, restoredSearch(back, fresh))
    }

    private companion object {
        const val W = 720
        const val H = 1280
        const val SDK = 35
        const val SETTLE = 1000L
        const val MAX_FRAMES = 200
        const val TILE_FRAMES = 2
        const val APPS = 10
        const val LETTERS = 38
        const val DRAG_FROM = 300f
        const val DRAG_STEP = 40f
        const val DRAG_STEPS = 20
        const val NAME = "name"
        const val ALBUM_ONLY = "field"
        const val MANY_LETTERS = "e"
        const val EMPTY_QUERY = "zzqx"
    }
}
