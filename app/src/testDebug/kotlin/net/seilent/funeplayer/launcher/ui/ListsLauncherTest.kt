package net.seilent.funeplayer.launcher.ui

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Roles
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Menu
import net.seilent.funekit.kit.cased
import net.seilent.funekit.kit.home.HomeGeo
import net.seilent.funekit.kit.home.HomeInk
import net.seilent.funekit.kit.motion.MorphKind
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.motion.Part
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.rolePx
import net.seilent.funekit.kit.stack.MovePaint
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.api.Busy
import net.seilent.funekit.api.Disconnected
import net.seilent.funekit.api.Expired
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Library
import net.seilent.funekit.api.LibraryView
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.Page
import net.seilent.funekit.api.Playlists
import net.seilent.funekit.api.Row
import net.seilent.funekit.api.TrackIds
import net.seilent.funekit.api.TrackSet
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.npInline
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.host.musicEntry
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.PageModel
import net.seilent.funekit.screens.music.artist.ARTIST_SONGS
import net.seilent.funekit.screens.music.artist.ArtistGeo
import net.seilent.funekit.screens.music.artist.ArtistModel
import net.seilent.funekit.screens.music.hub.HUB_PLAYLISTS
import net.seilent.funekit.screens.music.hub.HUB_SONGS
import net.seilent.funekit.screens.music.hub.HubGeo
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funekit.screens.music.lists.HistoryModel
import net.seilent.funekit.screens.music.lists.ListViewModel
import net.seilent.funekit.screens.music.lists.PlaylistsGeo
import net.seilent.funekit.screens.music.lists.PlaylistsModel
import net.seilent.funekit.screens.music.lists.PlaylistsPaint
import net.seilent.funekit.screens.music.lists.playlistsCount
import net.seilent.funekit.screens.music.overlay.ADD_TO_PLAYLIST
import net.seilent.funekit.screens.music.overlay.GO_TO_ALBUM
import net.seilent.funekit.screens.music.overlay.NEW_PLAYLIST
import net.seilent.funekit.screens.music.overlay.OPEN_PLAYLIST
import net.seilent.funekit.screens.music.overlay.RENAME_PLAYLIST
import net.seilent.funekit.screens.music.overlay.PLAY
import org.junit.Assert.assertEquals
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
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class ListsLauncherTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val window = Window(W, H, SDK, none, none, none, none, none)
    private val home = scale(window, Nav.None, Surface.Home)
    private val page = scale(window, Nav.None, Surface.Page)
    private val np = scale(window, Nav.None, Surface.NowPlaying)
    private val holdMs = Tok.input_keyHoldMs.toLong()
    private val fake = frozenFake(FakeSet.Demo)
    private var expire = false
    private var gate: CompletableDeferred<Unit>? = null
    private var pageGate: CompletableDeferred<Unit>? = null
    private var gated: (Listing) -> Boolean = { false }
    private var gatedReads = 0
    private var countFails: Exception? = null
    private var ink: HomeInk? = null
    private var idsRead = 0
    private val library = object : Library by fake.library {
        override fun view(): LibraryView = paged(fake.library.view())

        override fun view(generation: Long): LibraryView {
            val v = paged(fake.library.view(generation))
            return object : LibraryView by v {
                override suspend fun trackIds(track: Long): TrackIds? {
                    gate?.await()
                    if (expire) throw Expired(generation)
                    return v.trackIds(track).also { idsRead++ }
                }
            }
        }
    }

    private fun paged(v: LibraryView): LibraryView = object : LibraryView by v {
        override suspend fun page(listing: Listing, offset: Int, count: Int): Page {
            if (listing == Listing.Playlists && count == 0) countFails?.let { throw it }
            if (!gated(listing)) return v.page(listing, offset, count)
            pageGate?.await()
            return v.page(listing, offset, count).also { gatedReads++ }
        }

        override suspend fun indexOf(listing: Listing, kind: Kind, id: Long): Int? {
            if (gated(listing)) pageGate?.await()
            return v.indexOf(listing, kind, id)
        }
    }
    private var addGate: CompletableDeferred<Unit>? = null
    private val playlists = object : Playlists by fake.playlists {
        override suspend fun create(tracks: TrackSet): Long? {
            addGate?.await()
            return fake.playlists.create(tracks)
        }
    }
    private val music = MusicSource(library, fake.player, fake.quickplay, fake.favorites, playlists, fake.lyrics)
    private lateinit var stack: PageStack<Screen>
    private lateinit var paint: MovePaint
    private lateinit var menu: Menu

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

    private fun models() = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages

    private fun model(sc: Screen?): PageModel? = (sc as? Screen.Music)?.let { models()[it.entry] }

    private fun launcher() {
        val apps = Apps(RuntimeEnvironment.getApplication(), Handler(Looper.getMainLooper()))
        npInline(rule.activity)
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(
                        apps, { null }, home, page, 0, false, {},
                        music = suspend { music }, npScale = np,
                        onMove = { paint = it }, onMenu = { menu = it }, onInks = { i, _ -> ink = i },
                    ) { stack = it }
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

    private fun hold(x: Float, y: Float) {
        sync()
        rule.onRoot().performTouchInput { down(Offset(x, y)) }
        apply()
        rule.mainClock.advanceTimeBy(holdMs + FRAME, ignoreFrameDuration = true)
        apply()
        rule.onRoot().performTouchInput { up() }
        settle()
        assertTrue("premise: the row sheet is open", stack.overlay?.kind == OverKind.Sheet)
    }

    private fun item(word: String): Float {
        val i = menu.items.indexOf(word)
        assertTrue("premise: the sheet offers $word", i >= 0)
        val pitch = px(Tok.settingsPitch, page.ppu)
        return menu.bottomPx - px(Tok.edge, page.ppu) - (menu.items.size - i) * pitch + pitch / 2f
    }

    private fun homeItem(k: HomeKey) {
        val keys = homeKeys(false)
        val em = rolePx(Roles.homeItem, home, home.stdPpu)
        val x = px(Tok.homeTextX, home.stdPpu) + em / 2f
        val y = Math.round(HomeGeo(home, keys.size).baseline(keys.indexOf(k)) * home.stdPpu) - em / 3f
        tap(x, y)
    }

    private fun playlists(): PlaylistsModel {
        launcher()
        homeItem(HomeKey.Playlists)
        rest()
        val m = model(stack.top) as PlaylistsModel
        assertTrue("premise: the set loaded", m.ready)
        return m
    }

    private fun rowY(r: Int): Float {
        val g = PlaylistsGeo(page)
        return (g.top + r * g.pitch + g.pitch / 2).toFloat()
    }

    private fun playSong() = runBlocking {
        val id = fake.library.view().page(Listing.Songs, 0, 1).rows.first().id
        fake.player.play(listOf(id), 0, 0)
    }

    private fun turnTo(kind: MoveKind) {
        var frames = 0
        while (stack.turn?.kind != kind || stack.phase == Phase.Rest) {
            frame()
            assertTrue("a $kind starts", ++frames < MAX_FRAMES)
        }
    }

    @Test
    fun theHomeItemsOpenPlaylistsAndHistoryWithT2AndBackClosesWithT4h() {
        launcher()
        for ((k, p) in listOf(HomeKey.Playlists to MusicPage.Playlists, HomeKey.History to MusicPage.History)) {
            homeItem(k)
            rest()
            assertEquals(MoveKind.T2, stack.move.kind)
            assertEquals(p, (stack.top as? Screen.Music)?.page)
            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            rest()
            assertEquals(MoveKind.T4h, stack.move.kind)
            assertTrue(stack.pages.isEmpty())
        }
    }

    @Test
    fun theHistoryPanesAreTheListsTheMoveStartHolds() {
        launcher()
        homeItem(HomeKey.History)
        rest()
        val m = model(stack.top) as HistoryModel
        assertTrue("the history panes are its lists", m.lists.isNotEmpty())
    }

    @Test
    fun playlistsRowZeroOpensNowPlayingOnlyWithATrack() {
        playlists()
        tap(X, rowY(0))
        settle()
        assertEquals("no track: nothing opens", MusicPage.Playlists, (stack.top as? Screen.Music)?.page)
        playSong()
        settle()
        tap(X, rowY(0))
        rest()
        assertEquals("row 0 opens now playing", MusicPage.NowPlaying, (stack.top as? Screen.Music)?.page)
    }

    @Test
    fun theHubNowPlayingRowOpensNowPlaying() {
        playSong()
        launcher()
        val sc = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        rule.runOnUiThread { stack.push(sc, MoveKind.T2) }
        rest()
        val m = model(sc) as HubModel
        rule.runOnUiThread { m.select(HUB_PLAYLISTS) }
        settle()
        settle()
        val g = HubGeo(page)
        tap(X, g.top + g.pitch(HUB_PLAYLISTS) / 2f)
        rest()
        assertEquals("the hub now playing row opens now playing", MusicPage.NowPlaying, (stack.top as? Screen.Music)?.page)
    }

    @Test
    fun openPlaylistPushesTheViewWithItsTitleOnItsFirstFrameFromTheFocusedRow() {
        val m = playlists()
        val title = m.rows.list(NIGHT_ROW)!!.title
        assertEquals("premise: the row's title fits its row, so the push keeps the row", NIGHT, title)
        hold(X, rowY(NIGHT_ROW))
        tap(X, item(OPEN_PLAYLIST))
        turnTo(MoveKind.T3)
        assertEquals("the push takes the focused row", NIGHT_ROW, stack.turn?.row)
        val v = model(stack.turn?.to) as ListViewModel
        assertEquals("the view's title is there on its first frame", title, v.title)
        rest()
        assertEquals(v, model(stack.top))
    }

    @Test
    fun aWritablePlaylistRenamesFromItsSheet() {
        val m = playlists()
        val r = (LIST_ROW until m.size).first { m.rows.list(it)?.writable == true }
        assertTrue("premise: a writable list row is on the page", rowY(r) < page.heightPx)
        val id = m.rows.list(r)!!.id
        hold(X, rowY(r))
        tap(X, item(RENAME_PLAYLIST))
        settle()
        assertEquals("rename playlist opens the typed entry", OverKind.Keyboard, stack.overlay?.kind)
        rule.onNode(hasSetTextAction()).performTextReplacement(RENAMED)
        apply()
        rule.onNode(hasSetTextAction()).performImeAction()
        settle()
        val rows = runBlocking { fake.library.view().page(Listing.Playlists, 0, m.size).rows }
        assertEquals("the list takes the typed name", RENAMED, rows.first { it.id == id }.title)
    }

    @Test
    fun theRowAPlaylistOpensFromIsHiddenOnEveryFlightFrame() {
        val m = playlists()
        assertEquals("premise: the row's title fits its row", NIGHT, m.rows.list(NIGHT_ROW)?.title)
        hold(X, rowY(NIGHT_ROW))
        tap(X, item(OPEN_PLAYLIST))
        turnTo(MoveKind.T3)
        val from = paint.ctx.rowHide?.paint as? PlaylistsPaint
        assertTrue("premise: the push morphs by its row", from != null && paint.ctx.hideRow == NIGHT_ROW)
        var frames = 0
        while (stack.phase != Phase.Rest) {
            assertEquals("the pushed row is hidden on every flight frame", NIGHT_ROW, from!!.hidden)
            frame()
            assertTrue(++frames < MAX_FRAMES)
        }
        rest()
        assertEquals("the landed move shows the row again", -1, from!!.hidden)
    }

    @Test
    fun aListRowPushMorphsByItsRowAndAnAccentRowByTheHeader() {
        val m = playlists()
        val r = NIGHT_ROW
        val l = m.rows.list(r)!!
        assertEquals("premise: the row's title fits its row", NIGHT, l.title)
        val head = Row(l.id, Kind.Playlist, l.title, "", null, writable = l.writable)
        rule.runOnUiThread { stack.push(Screen.Music(musicEntry(stack.entry(), MusicPage.ListView(Listing.PlaylistTracks(l.id)), MoveKind.T3, (stack.top as? Screen.Music)?.music, models(), r, head)), MoveKind.T3, r) }
        turnTo(MoveKind.T3)
        assertEquals("a list row morphs by its row", MorphKind.Row, paint.ctx.ends.morphKind)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rest()
        runBlocking { fake.player.play(Listing.PlaylistTracks(l.id), fake.library.generation.value, 0, 0) }
        settle()
        settle()
        assertTrue("premise: the row takes the accent", m.rowModel(r)?.accent == true)
        rule.runOnUiThread { stack.push(Screen.Music(musicEntry(stack.entry(), MusicPage.ListView(Listing.PlaylistTracks(l.id)), MoveKind.T3, (stack.top as? Screen.Music)?.music, models(), r, head)), MoveKind.T3, r) }
        turnTo(MoveKind.T3)
        assertNotEquals("an accent row gives no row word", MorphKind.Row, paint.ctx.ends.morphKind)
    }

    @Test
    fun theHubPlaylistsRowPairsWithItsMapRow() {
        launcher()
        val sc = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        rule.runOnUiThread { stack.push(sc, MoveKind.T2) }
        rest()
        val m = model(sc) as HubModel
        rule.runOnUiThread { m.select(HUB_PLAYLISTS) }
        settle()
        settle()
        val r = NIGHT_ROW
        val l = m.pane.row(m.pane.cell(r, 0))!!
        assertEquals("premise: the row's title fits its row", NIGHT, l.title)
        val head = Row(l.id, Kind.Playlist, l.title, "", null, writable = l.writable)
        rule.runOnUiThread { stack.push(Screen.Music(musicEntry(stack.entry(), MusicPage.ListView(Listing.PlaylistTracks(l.id)), MoveKind.T3, (stack.top as? Screen.Music)?.music, models(), r, head)), MoveKind.T3, r) }
        turnTo(MoveKind.T3)
        assertEquals("the hub playlists row morphs by its map row", MorphKind.Row, paint.ctx.ends.morphKind)
    }

    @Test
    fun goToAlbumPushesTheAlbumWithItsHead() {
        launcher()
        val sc = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        rule.runOnUiThread { stack.push(sc, MoveKind.T2) }
        rest()
        val m = model(sc) as HubModel
        rule.runOnUiThread { m.select(HUB_SONGS) }
        settle()
        settle()
        val g = HubGeo(page)
        hold(X, g.top + SONG_ROW * g.pitch(HUB_SONGS) + g.pitch(HUB_SONGS) / 2f)
        tap(X, item(GO_TO_ALBUM))
        rest()
        val top = stack.top as Screen.Music
        assertTrue("the album page is pushed", top.page is MusicPage.Album)
        assertEquals((top.page as MusicPage.Album).id, top.music.head?.id)
    }

    @Test
    fun goToAlbumFromAnArtistSongSheetOfACoverlessAlbumPushesT3z() {
        launcher()
        val hub = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        rule.runOnUiThread { stack.push(hub, MoveKind.T2) }
        rest()
        val (artist, index) = runBlocking {
            val v = fake.library.view()
            val song = v.page(Listing.Songs, 0, v.page(Listing.Songs, 0, 0).total).rows.first { it.title == COVERLESS_SONG }
            val a = requireNotNull(v.trackIds(song.id)).artists.first()
            val album = requireNotNull(requireNotNull(v.trackIds(song.id)).album)
            val head = v.page(Listing.Albums, requireNotNull(v.indexOf(Listing.Albums, Kind.Album, album)), 1).rows.single()
            assertNull("premise: the album has no cover", head.art)
            val l = Listing.ArtistTracks(a)
            a to v.page(l, 0, v.page(l, 0, 0).total).rows.indexOfFirst { it.id == song.id }
        }
        assertTrue("premise: the song is on the artist page", index >= 0)
        val sc = Screen.Music(MusicEntry(stack.entry(), MusicPage.Artist(artist)))
        rule.runOnUiThread { stack.push(sc, MoveKind.T3) }
        rest()
        val am = model(sc) as ArtistModel
        rule.runOnUiThread { am.pivot = ARTIST_SONGS }
        settle()
        settle()
        val g = ArtistGeo(page)
        val t = am.panes[ARTIST_SONGS].track
        hold(X, g.rowTop(t, index) + (t.topOf(index + 1) - t.topOf(index)) / 2f)
        tap(X, item(GO_TO_ALBUM))
        turnTo(MoveKind.T3z)
    }

    @Test
    fun anExpiredGoToAlbumReadClosesTheSheetWithNoPush() {
        launcher()
        val sc = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        rule.runOnUiThread { stack.push(sc, MoveKind.T2) }
        rest()
        val m = model(sc) as HubModel
        rule.runOnUiThread { m.select(HUB_SONGS) }
        settle()
        settle()
        val g = HubGeo(page)
        hold(X, g.top + SONG_ROW * g.pitch(HUB_SONGS) + g.pitch(HUB_SONGS) / 2f)
        expire = true
        tap(X, item(GO_TO_ALBUM))
        rest()
        assertNull("the refused push closes the sheet", stack.overlay)
        assertEquals(sc, stack.top)
    }

    @Test
    fun thePickerSwapsInWithItsItemsAndNoSnapshotAndAPickCloses() {
        launcher()
        val sc = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        rule.runOnUiThread { stack.push(sc, MoveKind.T2) }
        rest()
        val m = model(sc) as HubModel
        rule.runOnUiThread { m.select(HUB_SONGS) }
        settle()
        settle()
        val g = HubGeo(page)
        hold(X, g.top + SONG_ROW * g.pitch(HUB_SONGS) + g.pitch(HUB_SONGS) / 2f)
        val snap = stack.snap
        tap(X, item(ADD_TO_PLAYLIST))
        frame()
        frame()
        assertEquals(NEW_PLAYLIST, menu.items.firstOrNull())
        assertEquals("the picker swap takes no snapshot", snap, stack.snap)
        settle()
        val before = lists()
        tap(X, item(NEW_PLAYLIST))
        rest()
        assertNull(stack.overlay)
        assertEquals(before + 1, lists())
    }

    @Test
    fun aSongSheetPickBeforeThePickerSwapsInRunsTheSongSheetsOwnAct() {
        launcher()
        val sc = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        rule.runOnUiThread { stack.push(sc, MoveKind.T2) }
        rest()
        val m = model(sc) as HubModel
        rule.runOnUiThread { m.select(HUB_SONGS) }
        settle()
        settle()
        val g = HubGeo(page)
        hold(X, g.top + SONG_ROW * g.pitch(HUB_SONGS) + g.pitch(HUB_SONGS) / 2f)
        val before = lists()
        val play = item(PLAY)
        val d = CompletableDeferred<Unit>()
        gated = { it == Listing.Playlists }
        pageGate = d
        tap(X, item(ADD_TO_PLAYLIST))
        settle()
        assertEquals("premise: the picker read waits at the gate", 0, gatedReads)
        rule.runOnUiThread { d.complete(Unit) }
        rule.mainClock.advanceTimeBy(1, ignoreFrameDuration = true)
        assertTrue("premise: the picker read has landed", gatedReads >= 2)
        assertTrue("premise: the picker has not swapped in", menu.items.contains(ADD_TO_PLAYLIST))
        tap(X, play)
        rest()
        assertEquals("the song sheet's own play ran and no list was made", before, lists())
    }

    @Test
    fun aSecondPickWhileTheFirstAddRunsAddsNothing() {
        launcher()
        val sc = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        rule.runOnUiThread { stack.push(sc, MoveKind.T2) }
        rest()
        val m = model(sc) as HubModel
        rule.runOnUiThread { m.select(HUB_SONGS) }
        settle()
        settle()
        val g = HubGeo(page)
        hold(X, g.top + SONG_ROW * g.pitch(HUB_SONGS) + g.pitch(HUB_SONGS) / 2f)
        tap(X, item(ADD_TO_PLAYLIST))
        settle()
        assertEquals("premise: the picker is up", NEW_PLAYLIST, menu.items.firstOrNull())
        val before = lists()
        val y = item(NEW_PLAYLIST)
        sync()
        rule.onRoot().performTouchInput {
            down(Offset(X, y))
            up()
            down(Offset(X, y))
            up()
        }
        rest()
        assertEquals("the picker takes one pick", before + 1, lists())
    }

    private fun hubSongs(): Screen.Music {
        launcher()
        val sc = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        rule.runOnUiThread { stack.push(sc, MoveKind.T2) }
        rest()
        val m = model(sc) as HubModel
        rule.runOnUiThread { m.select(HUB_SONGS) }
        settle()
        settle()
        return sc
    }

    private fun songY(r: Int): Float {
        val g = HubGeo(page)
        return g.top + r * g.pitch(HUB_SONGS) + g.pitch(HUB_SONGS) / 2f
    }

    @Test
    fun aGoToAlbumWhoseSheetWasReplacedDuringItsReadPushesNothing() {
        val sc = hubSongs()
        hold(X, songY(SONG_ROW))
        val d = CompletableDeferred<Unit>()
        gate = d
        tap(X, item(GO_TO_ALBUM))
        rule.runOnUiThread { stack.close() }
        rest()
        gate = null
        hold(X, songY(SONG_ROW + 1))
        val other = stack.overlay
        d.complete(Unit)
        rest()
        assertEquals("the read of a replaced sheet pushes nothing", sc, stack.top)
        assertTrue("the sheet opened after it stays open", other != null && stack.overlay === other)
    }

    @Test
    fun aGoToAlbumReadThatLandsWhileItsSheetClosesTakesNoSnapshot() {
        val sc = hubSongs()
        hold(X, songY(SONG_ROW))
        val d = CompletableDeferred<Unit>()
        gate = d
        tap(X, item(GO_TO_ALBUM))
        val o = requireNotNull(stack.overlay)
        rule.runOnUiThread { stack.close() }
        var frames = 0
        while (!o.closing) {
            frame()
            assertTrue("premise: the sheet closes", stack.overlay === o && ++frames < MAX_FRAMES)
        }
        val snap = stack.snap
        val reads = idsRead
        rule.runOnUiThread { d.complete(Unit) }
        while (idsRead == reads) {
            frame()
            assertTrue("premise: the read lands while the sheet closes", stack.overlay === o && ++frames < MAX_FRAMES)
        }
        repeat(LATE_FRAMES) {
            frame()
            assertTrue("premise: the sheet is still closing", stack.overlay === o)
        }
        assertEquals("a read that lands while its sheet closes takes no snapshot", snap, stack.snap)
        rest()
        assertEquals(sc, stack.top)
    }

    @Test
    fun aPickedAddThatLandsWhileThePickerClosesTakesNoSnapshot() {
        hubSongs()
        hold(X, songY(SONG_ROW))
        tap(X, item(ADD_TO_PLAYLIST))
        settle()
        assertEquals("premise: the picker is up", NEW_PLAYLIST, menu.items.firstOrNull())
        val before = lists()
        val d = CompletableDeferred<Unit>()
        addGate = d
        tap(X, item(NEW_PLAYLIST))
        val o = requireNotNull(stack.overlay)
        rule.runOnUiThread { stack.close() }
        var frames = 0
        while (!o.closing) {
            frame()
            assertTrue("premise: the picker closes", stack.overlay === o && ++frames < MAX_FRAMES)
        }
        val snap = stack.snap
        rule.runOnUiThread { d.complete(Unit) }
        while (lists() == before) {
            frame()
            assertTrue("premise: the add lands while the picker closes", stack.overlay === o && ++frames < MAX_FRAMES)
        }
        repeat(LATE_FRAMES) {
            frame()
            assertTrue("premise: the picker is still closing", stack.overlay === o)
        }
        assertEquals("premise: the add ran", before + 1, lists())
        assertEquals("a late add takes no snapshot of the closing picker", snap, stack.snap)
    }

    @Test
    fun aPickedAddThatLandsUnderAnotherSheetLeavesItOpen() {
        hubSongs()
        hold(X, songY(SONG_ROW))
        tap(X, item(ADD_TO_PLAYLIST))
        settle()
        assertEquals("premise: the picker is up", NEW_PLAYLIST, menu.items.firstOrNull())
        val d = CompletableDeferred<Unit>()
        addGate = d
        tap(X, item(NEW_PLAYLIST))
        rule.runOnUiThread { stack.close() }
        rest()
        addGate = null
        hold(X, songY(SONG_ROW + 1))
        val other = requireNotNull(stack.overlay)
        rule.runOnUiThread { d.complete(Unit) }
        rest()
        assertTrue("the sheet opened while the add ran stays open", stack.overlay === other && !other.closing)
    }

    @Test
    fun openPlaylistOfAListDeletedSinceTheSheetOpenedPushesNothing() {
        val m = playlists()
        val l = m.rows.list(NIGHT_ROW)!!
        hold(X, rowY(NIGHT_ROW))
        runBlocking { fake.playlists.delete(l.id) }
        tap(X, item(OPEN_PLAYLIST))
        rest()
        assertEquals("a gone list opens no view", MusicPage.Playlists, (stack.top as? Screen.Music)?.page)
        assertNull("the sheet closes", stack.overlay)
    }

    @Test
    fun aRefusedPushClosesTheSheet() {
        val m = playlists()
        hold(X, rowY(NIGHT_ROW))
        val d = CompletableDeferred<Unit>()
        gated = { it == Listing.Playlists }
        pageGate = d
        tap(X, item(OPEN_PLAYLIST))
        val o = requireNotNull(stack.overlay)
        rule.runOnUiThread {
            stack.swapMenu(o) {}
            d.complete(Unit)
        }
        var frames = 0
        while (!o.moving(stack.clock) && stack.overlay === o) {
            frame()
            assertTrue("the swap runs", ++frames < MAX_FRAMES)
        }
        assertTrue("premise: the sheet is moving when the push is asked", o.moving(stack.clock))
        rest()
        assertEquals("the refused push opens no view", MusicPage.Playlists, (stack.top as? Screen.Music)?.page)
        assertNull("the refused push closes the sheet", stack.overlay)
        assertTrue(m.ready)
    }

    @Test
    fun theViewHoldsItsContentUntilItsFirstWindowAndBackPopsItWithT4() {
        val m = playlists()
        val l = m.rows.list(NIGHT_ROW)!!
        val d = CompletableDeferred<Unit>()
        gated = { it == Listing.PlaylistTracks(l.id) }
        pageGate = d
        hold(X, rowY(NIGHT_ROW))
        tap(X, item(OPEN_PLAYLIST))
        turnTo(MoveKind.T3)
        repeat(HELD_FRAMES) { frame() }
        assertTrue("premise: the T3 still runs", stack.phase != Phase.Rest && stack.turn?.kind == MoveKind.T3)
        val ready = (model(stack.turn?.to) as ListViewModel).ready
        assertTrue("the view holds its content before its first window, ready $ready", stack.move.held(Part.Content))
        rule.runOnUiThread { d.complete(Unit) }
        rest()
        val v = model(stack.top) as ListViewModel
        assertTrue(v.ready)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rest()
        assertEquals(MoveKind.T4, stack.move.kind)
        assertEquals(MusicPage.Playlists, (stack.top as? Screen.Music)?.page)
    }

    @Test
    fun theHubNowPlayingRowDoesNothingWithNoTrack() {
        launcher()
        val sc = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        rule.runOnUiThread { stack.push(sc, MoveKind.T2) }
        rest()
        val m = model(sc) as HubModel
        rule.runOnUiThread { m.select(HUB_PLAYLISTS) }
        settle()
        settle()
        val g = HubGeo(page)
        tap(X, g.top + g.pitch(HUB_PLAYLISTS) / 2f)
        rest()
        assertEquals("no track: the now playing row opens nothing", sc, stack.top)
    }

    @Test
    fun aListsCountReadWhileThePlayerIsGoneLogsAndKeepsTheSub() {
        launcher()
        val sub = listsSub()
        assertEquals("premise: the sub counts the lists", cased(playlistsCount(lists()), Roles.homeSubtitle), sub)
        val ids = runBlocking { fake.library.view().page(Listing.Playlists, 0, LISTS).rows.filter { it.writable }.map { it.id } }
        assertTrue("premise: two writable lists to delete", ids.size >= 2)
        countFails = Disconnected()
        runBlocking { fake.playlists.delete(ids[0]) }
        settle()
        countFails = Busy()
        runBlocking { fake.playlists.delete(ids[1]) }
        settle()
        assertEquals(listOf("lists: player disconnected", "lists: busy"), ShadowLog.getLogsForTag(TAG).map { it.msg }.filter { it.startsWith("lists:") })
        assertEquals(sub, listsSub())
    }

    private fun listsSub(): String = requireNotNull(ink).let { it.subs[it.keys.indexOf(HomeKey.Playlists)].text }

    private fun lists(): Int = runBlocking { fake.library.view().page(Listing.Playlists, 0, 0).total }

    private companion object {
        const val W = 720
        const val H = 1280
        const val SDK = 35
        const val FRAME = 16L
        const val SETTLE = 1000L
        const val MAX_FRAMES = 200
        const val X = 360f
        const val LIST_ROW = 2
        const val SONG_ROW = 3
        const val NIGHT_ROW = 3
        const val HELD_FRAMES = 3
        const val LATE_FRAMES = 6
        const val NIGHT = "Night Drive"
        const val COVERLESS_SONG = "Dialogue"
        const val LISTS = 10
        const val RENAMED = "Road Mix"
        const val TAG = "fp-player"
    }
}
