package net.seilent.funeplayer.launcher.ui

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import net.seilent.funekit.Dpi
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Roles
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.home.HomeGeo
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.rolePx
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.kit.touch.ListTouch
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.Row
import net.seilent.funekit.api.TrackSet
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.npInline
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.HUB_ALBUMS
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.PageModel
import net.seilent.funekit.screens.music.albcol.AlbumColModel
import net.seilent.funekit.screens.music.album.AlbumModel
import net.seilent.funekit.screens.music.artist.ARTIST_SONGS
import net.seilent.funekit.screens.music.artist.ArtistModel
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funekit.screens.music.hub.SEARCH_SONGS
import net.seilent.funekit.screens.music.hub.hubLine
import net.seilent.funekit.screens.music.lists.HISTORY_NEW
import net.seilent.funekit.screens.music.lists.HistoryModel
import net.seilent.funekit.screens.music.lists.ListViewModel
import net.seilent.funekit.screens.music.lists.PlaylistsModel
import net.seilent.funekit.screens.music.queue.QueueModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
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
@Config(sdk = [35])
class MoveStartTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val context: Application = RuntimeEnvironment.getApplication()
    private val none = Insets(0, 0, 0, 0)
    private val a105 = Window(720, 1280, 35, none, none, none, none, none, Dpi(406.4f, 406.4f, 360, 720, 1280, 1, 720, 1280))
    private val phone = Window(1080, 2160, 35, none, none, none, none, none, Dpi(403.411f, 403.411f, 440, 1080, 2160, 1, 1080, 2160))
    private lateinit var page: Scale
    private lateinit var stack: PageStack<Screen>
    private lateinit var drawer: ListTouch
    private lateinit var open: (Boolean) -> Unit

    private val fake = frozenFake(FakeSet.Demo)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)

    private fun launcher(w: Window, source: MusicSource? = music) {
        installApps(context, APPS)
        val home = scale(w, Nav.None, Surface.Home)
        page = scale(w, Nav.None, Surface.Page)
        val apps = Apps(context, Handler(Looper.getMainLooper()))
        npInline(rule.activity)
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(
                        apps, { null }, home, page, 0, false, {},
                        onLists = { d, _, o ->
                            drawer = d
                            open = o
                        },
                        music = source?.let { m -> suspend { m } },
                    ) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }

    private fun settle() {
        rule.runOnUiThread { Snapshot.sendApplyNotifications() }
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        rule.runOnUiThread { Snapshot.sendApplyNotifications() }
        rule.mainClock.advanceTimeBy(FRAME)
    }

    private fun openDrawer() {
        rule.runOnUiThread { open(true) }
        settle()
        assertEquals(Phase.Rest, stack.phase)
        assertEquals(Screen.Drawer, stack.top)
        assertEquals(0, drawer.px)
    }

    private fun fling() {
        val x = page.widthPx / 2f
        val y = page.heightPx * LOW
        rule.onRoot().performTouchInput {
            down(Offset(x, y))
            repeat(STEPS) { moveBy(Offset(0f, -page.heightPx * STEP_SHARE), delayMillis = STEP_MS) }
            up()
        }
        rule.mainClock.advanceTimeBy(FRAME * 3)
        assertTrue(drawer.scroll.flinging)
        assertTrue(drawer.moving)
    }

    private fun pull() {
        val x = page.widthPx / 2f
        val y = page.heightPx * HIGH
        rule.onRoot().performTouchInput {
            down(Offset(x, y))
            repeat(STEPS) { moveBy(Offset(0f, page.heightPx * STEP_SHARE), delayMillis = STEP_MS) }
            advanceEventTime(HOLD_MS)
            up()
        }
        rule.mainClock.advanceTimeBy(FRAME * 2)
        assertTrue(drawer.scroll.returning)
        assertNotEquals(0f, drawer.over)
    }

    private fun back(kind: MoveKind = MoveKind.T4h) {
        rule.runOnUiThread {
            stack.back { kind }
            Snapshot.sendApplyNotifications()
        }
    }

    private fun firstMoveFrame(kind: MoveKind = MoveKind.T4h) {
        var frames = 0
        while (stack.turn == null) {
            rule.mainClock.advanceTimeByFrame()
            assertTrue(++frames < MAX_FRAMES)
        }
        assertEquals(kind, stack.turn?.kind)
    }

    private fun backFreezesTheFling(w: Window) {
        launcher(w)
        openDrawer()
        fling()
        back()
        firstMoveFrame()
        val at = drawer.px
        assertTrue(at > 0)
        assertFalse(drawer.scroll.flinging)
        assertFalse(drawer.moving)
        while (stack.phase != Phase.Rest) {
            rule.mainClock.advanceTimeByFrame()
            assertEquals(at, drawer.px)
        }
        assertTrue(stack.pages.isEmpty())
        repeat(SETTLE_FRAMES) {
            rule.mainClock.advanceTimeByFrame()
            assertEquals(at, drawer.px)
        }
    }

    private fun backLandsTheReturn(w: Window) {
        launcher(w)
        openDrawer()
        pull()
        back()
        firstMoveFrame()
        assertEquals(0f, drawer.over)
        assertFalse(drawer.scroll.returning)
        assertFalse(drawer.moving)
        assertEquals(0, drawer.px)
    }

    private fun backMidDragCancelsTheDrag(w: Window) {
        launcher(w)
        openDrawer()
        val x = page.widthPx / 2f
        val dy = -page.heightPx * STEP_SHARE
        rule.onRoot().performTouchInput {
            down(Offset(x, page.heightPx * LOW))
            repeat(STEPS) { moveBy(Offset(0f, dy), delayMillis = STEP_MS) }
        }
        assertTrue(drawer.scroll.dragging)
        back()
        firstMoveFrame()
        val at = drawer.px
        assertFalse(drawer.scroll.dragging)
        assertFalse(drawer.moving)
        rule.onRoot().performTouchInput {
            repeat(STEPS) { moveBy(Offset(0f, dy), delayMillis = STEP_MS) }
            up()
        }
        assertEquals(at, drawer.px)
        while (stack.phase != Phase.Rest) {
            rule.mainClock.advanceTimeByFrame()
            assertEquals(at, drawer.px)
            assertFalse(drawer.moving)
        }
        repeat(SETTLE_FRAMES) {
            rule.mainClock.advanceTimeByFrame()
            assertEquals(at, drawer.px)
        }
    }

    private fun reopenStaysAtRowZero(w: Window) {
        launcher(w)
        openDrawer()
        fling()
        back()
        firstMoveFrame()
        rule.mainClock.advanceTimeByFrame()
        assertTrue(stack.moving)
        rule.runOnUiThread {
            open(true)
            Snapshot.sendApplyNotifications()
        }
        assertEquals(0, drawer.px)
        while (stack.phase != Phase.Rest) {
            rule.mainClock.advanceTimeByFrame()
            assertEquals(0, drawer.px)
        }
        assertNull(stack.top)
        rule.runOnUiThread {
            open(true)
            Snapshot.sendApplyNotifications()
        }
        var frames = 0
        while (stack.turn == null) {
            rule.mainClock.advanceTimeByFrame()
            assertEquals(0, drawer.px)
            assertTrue(++frames < MAX_FRAMES)
        }
        while (stack.phase != Phase.Rest) {
            rule.mainClock.advanceTimeByFrame()
            assertEquals(0, drawer.px)
        }
        assertEquals(Screen.Drawer, stack.top)
        assertFalse(drawer.moving)
        assertEquals(0, drawer.px)
    }

    private fun openHub(filled: Boolean = true): HubModel {
        val screen = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        rule.runOnUiThread {
            stack.push(screen, MoveKind.T2)
            Snapshot.sendApplyNotifications()
        }
        settle()
        var frames = 0
        while (stack.phase != Phase.Rest) {
            rule.mainClock.advanceTimeByFrame()
            assertTrue(++frames < MAX_FRAMES)
        }
        assertEquals(screen, stack.top)
        val m = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[screen.entry] as HubModel
        settle()
        if (filled) assertTrue((m.pane.map?.count ?: 0) > 0)
        return m
    }

    private fun hubList(m: HubModel): ListTouch = m.lists[m.pivot]

    private fun flingHub(m: HubModel) {
        val x = page.widthPx / 2f
        val y = page.heightPx * LOW
        rule.onRoot().performTouchInput {
            down(Offset(x, y))
            repeat(STEPS) { moveBy(Offset(0f, -page.heightPx * STEP_SHARE), delayMillis = STEP_MS) }
            up()
        }
        rule.mainClock.advanceTimeBy(FRAME * 3)
        assertTrue(hubList(m).scroll.flinging)
        assertTrue(hubList(m).moving)
    }

    private fun backFreezesTheHubFling(w: Window) {
        launcher(w)
        val m = openHub()
        val list = hubList(m)
        flingHub(m)
        back()
        firstMoveFrame()
        val at = list.px
        assertTrue(at > 0)
        assertFalse(list.scroll.flinging)
        assertFalse(list.moving)
        while (stack.phase != Phase.Rest) {
            rule.mainClock.advanceTimeByFrame()
            assertEquals(at, list.px)
        }
        assertTrue(stack.pages.isEmpty())
        repeat(SETTLE_FRAMES) {
            rule.mainClock.advanceTimeByFrame()
            assertEquals(at, list.px)
        }
    }

    private fun openList(screen: Screen.Music): PageModel {
        rule.runOnUiThread {
            stack.push(screen, MoveKind.T2)
            Snapshot.sendApplyNotifications()
        }
        settle()
        var frames = 0
        while (stack.phase != Phase.Rest) {
            rule.mainClock.advanceTimeByFrame()
            assertTrue(++frames < MAX_FRAMES)
        }
        settle()
        return requireNotNull(ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[screen.entry])
    }

    private fun backFreezesTheListFling(screen: Screen.Music, kind: MoveKind, prep: (PageModel) -> Unit = {}) {
        launcher(a105)
        val opened = openList(screen)
        rule.runOnUiThread { prep(opened) }
        settle()
        val pane = when (val m = opened) {
            is HistoryModel -> m.pane
            is ListViewModel -> m.pane
            is PlaylistsModel -> m.pane
            else -> null
        }
        val list = requireNotNull(pane).lists.single()
        val x = page.widthPx / 2f
        val y = page.heightPx * LOW
        rule.onRoot().performTouchInput {
            down(Offset(x, y))
            repeat(STEPS) { moveBy(Offset(0f, -page.heightPx * STEP_SHARE), delayMillis = STEP_MS) }
            up()
        }
        rule.mainClock.advanceTimeBy(FRAME * 3)
        assertTrue("premise: the list flings", list.scroll.flinging && list.moving)
        back(kind)
        firstMoveFrame(kind)
        val at = list.px
        assertFalse("the move start stops the fling", list.scroll.flinging)
        while (stack.phase != Phase.Rest) {
            rule.mainClock.advanceTimeByFrame()
            assertEquals("the list holds where the move starts", at, list.px)
        }
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun aBackDuringAHistoryFlingHoldsTheListWhereTheT4hStarts() = backFreezesTheListFling(Screen.Music(MusicEntry(0, MusicPage.History)), MoveKind.T4h) { m ->
        m as HistoryModel
        m.switchTo(HISTORY_NEW, SystemClock.uptimeMillis())
        m.land()
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun aBackDuringAPlaylistsFlingHoldsTheListWhereTheT4hStarts() {
        repeat(MANY_LISTS) { runBlocking { fake.playlists.create(TrackSet.Listed(Listing.Songs, fake.library.generation.value)) } }
        backFreezesTheListFling(Screen.Music(MusicEntry(0, MusicPage.Playlists)), MoveKind.T4h)
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun aBackDuringAPlaylistViewFlingHoldsTheListWhereTheT4nStarts() {
        val id = runBlocking { fake.playlists.create(TrackSet.Listed(Listing.Songs, fake.library.generation.value)) }!!
        backFreezesTheListFling(Screen.Music(MusicEntry(0, MusicPage.ListView(Listing.PlaylistTracks(id)), head = Row(id, Kind.Playlist, "playlist 1", "", null, writable = true))), MoveKind.T4n)
    }

    private fun reopenedHubStaysAtRowZero(w: Window) {
        launcher(w)
        val first = openHub()
        flingHub(first)
        back()
        firstMoveFrame()
        while (stack.phase != Phase.Rest) rule.mainClock.advanceTimeByFrame()
        assertNull(stack.top)
        val screen = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        rule.runOnUiThread {
            stack.push(screen, MoveKind.T2)
            Snapshot.sendApplyNotifications()
        }
        var frames = 0
        while (stack.turn == null) {
            rule.mainClock.advanceTimeByFrame()
            assertTrue(++frames < MAX_FRAMES)
        }
        assertEquals(MoveKind.T2, stack.turn?.kind)
        val m = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[screen.entry] as HubModel
        assertTrue(m.panes[HUB_ALBUMS] === first.panes[HUB_ALBUMS])
        while (stack.phase != Phase.Rest) {
            rule.mainClock.advanceTimeByFrame()
            assertEquals(0, m.pane.track.q)
        }
        repeat(SETTLE_FRAMES) {
            rule.mainClock.advanceTimeByFrame()
            assertEquals(0, m.pane.track.q)
        }
    }

    private fun pushAndRest(screen: Screen.Music, kind: MoveKind) {
        rule.runOnUiThread {
            stack.push(screen, kind)
            Snapshot.sendApplyNotifications()
        }
        settle()
        var frames = 0
        while (stack.phase != Phase.Rest) {
            rule.mainClock.advanceTimeByFrame()
            assertTrue(++frames < SETTLE / FRAME)
        }
        assertEquals(screen, stack.top)
    }

    private fun openQueue(): QueueModel {
        runBlocking { fake.player.play(Listing.Songs, fake.library.generation.value, 0, 0) }
        pushAndRest(Screen.Music(MusicEntry(stack.entry(), MusicPage.NowPlaying)), MoveKind.T7)
        val screen = Screen.Music(MusicEntry(stack.entry(), MusicPage.Queue))
        pushAndRest(screen, MoveKind.T3)
        val m = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[screen.entry] as QueueModel
        settle()
        assertTrue(m.size > 0)
        assertEquals(1, m.lists.size)
        return m
    }

    private fun backFreezesTheQueueFling(w: Window) {
        launcher(w)
        val m = openQueue()
        val list = m.lists.first()
        val x = page.widthPx / 2f
        val y = page.heightPx * LOW
        rule.onRoot().performTouchInput {
            down(Offset(x, y))
            repeat(STEPS) { moveBy(Offset(0f, -page.heightPx * STEP_SHARE), delayMillis = STEP_MS) }
            up()
        }
        rule.mainClock.advanceTimeBy(FRAME * 3)
        assertTrue(list.scroll.flinging)
        assertTrue(list.moving)
        back(MoveKind.T4)
        firstMoveFrame(MoveKind.T4)
        val at = m.track.q
        assertTrue(at > 0)
        assertEquals(at, list.px)
        assertFalse(list.scroll.flinging)
        assertFalse(list.moving)
        while (stack.phase != Phase.Rest) {
            rule.mainClock.advanceTimeByFrame()
            assertEquals(at, m.track.q)
        }
        assertEquals(MusicPage.NowPlaying, (stack.top as? Screen.Music)?.page)
        repeat(SETTLE_FRAMES) {
            rule.mainClock.advanceTimeByFrame()
            assertEquals(at, m.track.q)
        }
    }

    private fun backFreezesThePageFling(list: ListTouch, q: () -> Int, under: MusicPage) {
        val x = page.widthPx / 2f
        val y = page.heightPx * LOW
        rule.onRoot().performTouchInput {
            down(Offset(x, y))
            repeat(STEPS) { moveBy(Offset(0f, -page.heightPx * STEP_SHARE), delayMillis = STEP_MS) }
            up()
        }
        rule.mainClock.advanceTimeBy(FRAME * 3)
        assertTrue("premise: the page list flings", list.scroll.flinging)
        back(MoveKind.T4)
        firstMoveFrame(MoveKind.T4)
        val at = q()
        assertTrue(at > 0)
        assertEquals(at, list.px)
        assertFalse(list.scroll.flinging)
        assertFalse(list.moving)
        while (stack.phase != Phase.Rest) {
            rule.mainClock.advanceTimeByFrame()
            assertEquals(at, q())
        }
        assertEquals(under, (stack.top as? Screen.Music)?.page)
        repeat(SETTLE_FRAMES) {
            rule.mainClock.advanceTimeByFrame()
            assertEquals(at, q())
        }
    }

    private fun musicHub(): Screen.Music {
        launcher(a105)
        val hub = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        pushAndRest(hub, MoveKind.T2)
        return hub
    }

    private fun pageModel(sc: Screen.Music): PageModel = requireNotNull(ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[sc.entry])

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun aBackDuringAnArtistSongsFlingHoldsItsListWhereTheT4Starts() {
        musicHub()
        val id = runBlocking {
            val v = fake.library.view()
            val n = v.page(Listing.Artists, 0, 0).total
            v.page(Listing.Artists, 0, n).rows.maxBy { v.page(Listing.ArtistTracks(it.id), 0, 0).total }.id
        }
        val sc = Screen.Music(MusicEntry(stack.entry(), MusicPage.Artist(id)))
        pushAndRest(sc, MoveKind.T3)
        val m = pageModel(sc) as ArtistModel
        rule.runOnUiThread {
            m.switchTo(ARTIST_SONGS, SystemClock.uptimeMillis())
            m.land()
        }
        settle()
        assertEquals(ARTIST_SONGS, m.pivot)
        backFreezesThePageFling(m.lists[ARTIST_SONGS], { m.panes[ARTIST_SONGS].track.q }, MusicPage.Hub)
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun aBackDuringASearchFlingHoldsItsListWhereTheT4Starts() {
        musicHub()
        val sc = Screen.Music(MusicEntry(stack.entry(), MusicPage.Search(MANY)))
        pushAndRest(sc, MoveKind.T3)
        val m = pageModel(sc) as HubModel
        rule.runOnUiThread { m.select(SEARCH_SONGS) }
        settle()
        assertTrue("premise: the songs pane holds many rows", (m.pane.map?.count ?: 0) > MANY_ROWS)
        backFreezesThePageFling(m.lists[SEARCH_SONGS], { m.pane.track.q }, MusicPage.Hub)
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun aBackDuringAColumnFlingHoldsItsListWhereTheT4Starts() {
        musicHub()
        val sc = Screen.Music(MusicEntry(stack.entry(), MusicPage.AlbumCol(0)))
        pushAndRest(sc, MoveKind.T3)
        val m = pageModel(sc) as AlbumColModel
        settle()
        assertTrue(m.count > 0)
        backFreezesThePageFling(m.lists.first(), { m.track.q }, MusicPage.Hub)
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun aBackDuringAnAlbumFlingHoldsItsListWhereTheT4Starts() {
        musicHub()
        val head = runBlocking {
            val v = fake.library.view()
            val n = v.page(Listing.Albums, 0, 0).total
            v.page(Listing.Albums, 0, n).rows.maxBy { it.count ?: 0 }
        }
        val sc = Screen.Music(MusicEntry(stack.entry(), MusicPage.Album(head.id), head = head))
        pushAndRest(sc, MoveKind.T3)
        val m = pageModel(sc) as AlbumModel
        settle()
        assertTrue(m.count > 0)
        backFreezesThePageFling(m.lists.first(), { m.track.q }, MusicPage.Hub)
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun aBackDuringAQueueFlingHoldsTheQueueListWhereTheT4StartsOnTheA105Page() = backFreezesTheQueueFling(a105)

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun aBackDuringAHubFlingHoldsTheHubListWhereTheT4hStartsOnTheA105Page() = backFreezesTheHubFling(a105)

    @Test
    @Config(qualifiers = "w1080dp-h2160dp-mdpi")
    fun aBackDuringAHubFlingHoldsTheHubListWhereTheT4hStartsOnThe1080x2160Page() = backFreezesTheHubFling(phone)

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun aHubOpenedWithT2AfterABackDuringItsFlingStartsAtRowZeroAndStaysThereOnTheA105Page() = reopenedHubStaysAtRowZero(a105)

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun aSecondVisitToAnEmptyLibraryShowsItsStatusLineAgain() {
        val empty = frozenFake(FakeSet.Empty)
        launcher(a105, MusicSource(empty.library, empty.player, empty.quickplay, empty.favorites, empty.playlists, empty.lyrics))
        val first = openHub(filled = false)
        assertEquals(0, first.songs)
        assertEquals(NO_ALBUMS, hubLine(HUB_ALBUMS, first.scanning, first.found, first.songs, first.pane.map?.count ?: 0, first.generation))
        back()
        firstMoveFrame()
        while (stack.phase != Phase.Rest) rule.mainClock.advanceTimeByFrame()
        assertNull(stack.top)
        val second = openHub(filled = false)
        assertTrue(second !== first)
        assertEquals(0, second.songs)
        assertEquals(NO_ALBUMS, hubLine(HUB_ALBUMS, second.scanning, second.found, second.songs, second.pane.map?.count ?: 0, second.generation))
    }

    private fun tapMusic(source: MusicSource?) {
        launcher(a105, source)
        val home = scale(a105, Nav.None, Surface.Home)
        val keys = homeKeys(false)
        val item = keys.indexOf(HomeKey.Music)
        val em = rolePx(Roles.homeItem, home, home.stdPpu)
        val x = px(Tok.homeTextX, home.stdPpu) + em / 2f
        val y = Math.round(HomeGeo(home, keys.size).baseline(item) * home.stdPpu) - em / 3f
        rule.onRoot().performTouchInput {
            down(Offset(x, y))
            up()
        }
        settle()
        settle()
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun theHomeMusicItemOpensTheHubWhenTheBuildHasALibrary() {
        tapMusic(music)
        assertTrue(stack.top is Screen.Music)
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun theHomeMusicItemPushesNothingWhenTheBuildHasNoLibrary() {
        tapMusic(null)
        assertNull(stack.top)
        assertNull(stack.turn)
        assertTrue(stack.pages.isEmpty())
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun aBackDuringADrawerFlingHoldsTheListWhereTheMoveStartsOnTheA105Page() = backFreezesTheFling(a105)

    private fun coast(list: ListTouch): Pair<Int, Long> {
        val x = page.widthPx / 2f
        val y = page.heightPx * LOW
        rule.onRoot().performTouchInput {
            down(Offset(x, y))
            repeat(STEPS) { moveBy(Offset(0f, -page.heightPx * STEP_SHARE), delayMillis = STEP_MS) }
            up()
        }
        var frames = 0
        while (!list.scroll.flinging) {
            rule.mainClock.advanceTimeByFrame()
            assertTrue(++frames < MAX_FRAMES)
        }
        val from = list.px
        val at = rule.mainClock.currentTime
        while (list.moving) {
            rule.mainClock.advanceTimeByFrame()
            assertFalse("premise: the coast meets no list end", list.scroll.returning)
            assertTrue(++frames < COAST_FRAMES)
        }
        return (list.px - from) to (rule.mainClock.currentTime - at)
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun onTheA105PageTheAppListCoastsTheAndroidSplineAndTheHubListKeepsTheDecay() {
        launcher(a105)
        assertFalse(page.coast)
        openDrawer()
        val (app, appMs) = coast(drawer)
        assertEquals(APP_TRAVEL, app.toFloat(), 1f)
        assertTrue("halts at $appMs", appMs >= APP_END && appMs < APP_END + FRAME)
        val m = openHub()
        assertEquals(HUB_ALBUMS, m.pivot)
        val (hub, hubMs) = coast(hubList(m))
        assertEquals(HUB_TRAVEL, hub.toFloat(), 1f)
        assertEquals(HUB_STEPS * FRAME, hubMs)
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-440dpi")
    fun aBackDuringADrawerFlingHoldsTheListWhereTheMoveStartsOnThe1080x2160Page() = backFreezesTheFling(phone)

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun aBackWhileTheDrawerReturnsLandsTheReturnOnTheMovesFirstFrameOnTheA105Page() = backLandsTheReturn(a105)

    @Test
    @Config(qualifiers = "w400dp-h800dp-440dpi")
    fun aBackWhileTheDrawerReturnsLandsTheReturnOnTheMovesFirstFrameOnThe1080x2160Page() = backLandsTheReturn(phone)

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun aBackWithAFingerStillDraggingTheDrawerCancelsTheDragOnTheA105Page() = backMidDragCancelsTheDrag(a105)

    @Test
    @Config(qualifiers = "w400dp-h800dp-440dpi")
    fun aBackWithAFingerStillDraggingTheDrawerCancelsTheDragOnThe1080x2160Page() = backMidDragCancelsTheDrag(phone)

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun aDrawerOpenedDuringTheMoveAfterAFlingStartsAtRowZeroAndStaysThereOnTheA105Page() = reopenStaysAtRowZero(a105)

    @Test
    @Config(qualifiers = "w400dp-h800dp-440dpi")
    fun aDrawerOpenedDuringTheMoveAfterAFlingStartsAtRowZeroAndStaysThereOnThe1080x2160Page() = reopenStaysAtRowZero(phone)

    companion object {
        private const val MANY = "e"
        private const val MANY_ROWS = 20
        private const val MANY_LISTS = 24
        private const val APPS = 60
        private const val NO_ALBUMS = "no albums"
        private const val FRAME = 16L
        private const val SETTLE = 1000L
        private const val SETTLE_FRAMES = 30
        private const val MAX_FRAMES = 10
        private const val STEPS = 10
        private const val STEP_MS = 10L
        private const val STEP_SHARE = 0.025f
        private const val HOLD_MS = 120L
        private const val LOW = 0.85f
        private const val HIGH = 0.4f
        private const val COAST_FRAMES = 200
        private const val APP_TRAVEL = 1464.13f
        private const val APP_END = 1307L
        private const val HUB_TRAVEL = 274.55f
        private const val HUB_STEPS = 38L
    }
}
