package net.seilent.funeplayer.launcher.ui

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.Dpi
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Menu
import net.seilent.funekit.kit.MenuForm
import net.seilent.funekit.kit.RowKind
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.motion.Overlay
import net.seilent.funekit.kit.np.NpLayout
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.quickplay.QpData
import net.seilent.funekit.kit.quickplay.QpItem
import net.seilent.funekit.kit.quickplay.QpKind
import net.seilent.funekit.kit.quickplay.QpLayout
import net.seilent.funekit.kit.quickplay.QuickplayState
import net.seilent.funekit.kit.quickplay.peekHit
import net.seilent.funekit.kit.quickplay.qpTiles
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.kit.touch.ListTouch
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Library
import net.seilent.funekit.api.LibraryView
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.TrackInfo
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.npInline
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funekit.screens.host.QpSource
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.albcol.AlbumColGeo
import net.seilent.funekit.screens.music.albcol.AlbumColModel
import net.seilent.funekit.screens.music.album.AlbumGeo
import net.seilent.funekit.screens.music.album.AlbumModel
import net.seilent.funekit.screens.music.artist.ArtistGeo
import net.seilent.funekit.screens.music.artist.ArtistModel
import net.seilent.funekit.screens.music.hub.HUB_SONGS
import net.seilent.funekit.screens.music.hub.HubGeo
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funekit.screens.music.hub.rowModel
import net.seilent.funekit.screens.music.overlay.GO_TO_ALBUM
import net.seilent.funekit.screens.music.overlay.INFO
import net.seilent.funekit.screens.music.overlay.PIN
import net.seilent.funekit.screens.music.overlay.UNPIN
import net.seilent.funekit.screens.music.overlay.sheetItems
import net.seilent.funekit.screens.music.queue.QueueGeo
import net.seilent.funekit.screens.music.queue.QueueModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class HoldTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val context: Application = RuntimeEnvironment.getApplication()
    private val none = Insets(0, 0, 0, 0)
    private val a105 = Window(720, 1280, 35, none, none, none, none, none, Dpi(406.4f, 406.4f, 360, 720, 1280, 1, 720, 1280))
    private val home = scale(a105, Nav.None, Surface.Home)
    private val page: Scale = scale(a105, Nav.None, Surface.Page)
    private val np: Scale = scale(a105, Nav.None, Surface.NowPlaying)
    private val geo = HubGeo(page)
    private val holdMs = Tok.input_keyHoldMs.toLong()
    private val slop = px(Tok.touchSlop, page.touchPpu).toFloat()
    private lateinit var stack: PageStack<Screen>
    private lateinit var menu: Menu
    private var ask by mutableLongStateOf(0L)

    private val fake = frozenFake(FakeSet.Demo)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)

    private fun launcher(src: MusicSource = music) {
        installApps(context, APPS)
        val apps = Apps(context, Handler(Looper.getMainLooper()))
        npInline(rule.activity)
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(apps, { null }, home, page, 0, false, {}, music = suspend { src }, npScale = np, npAsk = ask, onMenu = { menu = it }) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }

    private fun apply() = rule.runOnUiThread { Snapshot.sendApplyNotifications() }

    private fun settle() {
        apply()
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        apply()
        rule.mainClock.advanceTimeByFrame()
        sync()
    }

    private fun sync() {
        if (rule.mainClock.currentTime < SystemClock.uptimeMillis()) rule.mainClock.advanceTimeBy(SystemClock.uptimeMillis() - rule.mainClock.currentTime)
        val d = rule.mainClock.currentTime - SystemClock.uptimeMillis()
        if (d > 0) ShadowSystemClock.advanceBy(Duration.ofMillis(d))
    }

    private fun step(ms: Long) {
        apply()
        rule.mainClock.advanceTimeBy(ms, ignoreFrameDuration = true)
        apply()
    }

    private fun model(sc: Screen.Music): HubModel = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[sc.entry] as HubModel

    private fun pushHub(): Screen.Music {
        val screen = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        rule.runOnUiThread {
            stack.push(screen, MoveKind.T2)
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeByFrame()
        apply()
        return screen
    }

    private fun songsHub(src: MusicSource = music): HubModel {
        launcher(src)
        val screen = pushHub()
        settle()
        var frames = 0
        while (stack.phase != Phase.Rest) {
            rule.mainClock.advanceTimeByFrame()
            assertTrue(++frames < MAX_FRAMES)
        }
        val m = model(screen)
        rule.runOnUiThread {
            m.select(HUB_SONGS)
            Snapshot.sendApplyNotifications()
        }
        settle()
        settle()
        assertEquals(screen, stack.top)
        assertTrue((m.pane.map?.count ?: 0) > SONG_ROW)
        return m
    }

    private fun rowY(r: Int): Float = geo.top + r * geo.pitch(HUB_SONGS) + geo.pitch(HUB_SONGS) / 2f

    private fun down(y: Float) = rule.onRoot().performTouchInput { down(Offset(page.widthPx / 2f, y)) }

    @Test
    fun aSongsRowHeldUnderTheHoldTimeOpensNothingAndAtItOpensItsSheetAndTheGestureDoesNothingMore() {
        val m = songsHub()
        val pn = m.pane
        assertEquals(RowKind.Item, m.rowModel(HUB_SONGS, SONG_ROW)?.kind)
        val item = pn.item(SONG_ROW, 0)
        val before = fake.player.state.value
        val list: ListTouch = m.lists[m.pivot]
        val px = list.px
        down(rowY(SONG_ROW))
        step(holdMs - FRAME - 1)
        rule.mainClock.advanceTimeByFrame()
        assertNull(stack.overlay)
        val title = pn.row(pn.cell(SONG_ROW, 0))!!.title
        assertEquals(item, pn.press.on.item)
        assertEquals(SONG_ROW, pn.glow.glow.key)
        step(1)
        settle()
        assertEquals(OverKind.Sheet, stack.overlay?.kind)
        assertEquals(MenuForm.Sheet, menu.form)
        assertEquals(title, menu.title)
        assertTrue(pn.press.on.item < 0)
        assertTrue(pn.press.back.item < 0)
        assertNull(pn.glow.glow.key)
        rule.onRoot().performTouchInput {
            moveBy(Offset(0f, -slop * FAR))
            up()
        }
        settle()
        assertEquals(px, list.px)
        assertEquals(before, fake.player.state.value)
    }

    @Test
    fun aMovePastTheSlopBeforeTheHoldTimeCancelsTheHold() {
        val m = songsHub()
        down(rowY(SONG_ROW))
        step(MOVE_AT)
        rule.onRoot().performTouchInput { moveBy(Offset(0f, -slop * FAR)) }
        step(holdMs)
        settle()
        assertNull(stack.overlay)
        rule.onRoot().performTouchInput { up() }
        settle()
        assertNull(stack.overlay)
        assertEquals(HUB_SONGS, m.pivot)
    }

    @Test
    fun aDividerRowHeldOpensNothing() {
        val m = songsHub()
        assertNotEquals(RowKind.Item, m.rowModel(HUB_SONGS, 0)?.kind)
        down(rowY(0))
        step(holdMs)
        settle()
        assertNull(stack.overlay)
        rule.onRoot().performTouchInput { up() }
        settle()
    }

    @Test
    fun aHubRowHeldFromADownDuringT2OpensNothing() {
        val first = songsHub()
        rule.runOnUiThread {
            stack.back { MoveKind.T4h }
            Snapshot.sendApplyNotifications()
        }
        settle()
        assertNull(stack.top)
        val screen = pushHub()
        step(FRAME)
        val m = model(screen)
        assertTrue(m !== first)
        rule.runOnUiThread {
            m.select(HUB_SONGS)
            Snapshot.sendApplyNotifications()
        }
        step(INTO_T2)
        assertNotEquals(Phase.Rest, stack.phase)
        down(rowY(SONG_ROW))
        step(holdMs)
        settle()
        assertNull(stack.overlay)
        rule.onRoot().performTouchInput { up() }
        settle()
        assertNull(stack.overlay)
    }

    private fun firstSong() = runBlocking { fake.library.view().page(Listing.Songs, 0, 1).rows.first() }

    @Test
    fun nowPlayingsTitleHeldOpensTheReadOnlyInfoSheetTitledWithTheTrackTitle() {
        val song = firstSong()
        runBlocking { fake.player.play(listOf(song.id), 0, 0) }
        launcher()
        settle()
        rule.runOnUiThread { ask = STAMP }
        settle()
        settle()
        assertEquals(MusicPage.NowPlaying, (stack.top as? Screen.Music)?.page)
        assertEquals(Phase.Rest, stack.phase)
        val g = NpLayout(np)
        rule.onRoot().performTouchInput { down(Offset((Tok.npTextX + g.s.w - Tok.edge) / 2f * g.p, (g.titleTopU + g.titleBottomU) / 2f * g.p)) }
        step(holdMs - FRAME - 1)
        rule.mainClock.advanceTimeByFrame()
        assertNull(stack.overlay)
        step(1)
        settle()
        assertEquals(OverKind.Sheet, stack.overlay?.kind)
        assertEquals(MenuForm.Sheet, menu.form)
        assertEquals(song.title, menu.title)
        assertTrue(menu.readOnly)
        rule.onRoot().performTouchInput { up() }
        settle()
        assertEquals(MusicPage.NowPlaying, (stack.top as? Screen.Music)?.page)
    }

    @Test
    fun aQueueRowHeldOpensItsSheetWithTheItemsOfItsTarget() {
        runBlocking { fake.player.play(Listing.Songs, fake.library.view().generation, 0, 0L) }
        launcher()
        val screen = Screen.Music(MusicEntry(stack.entry(), MusicPage.Queue))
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
        assertEquals(screen, stack.top)
        val m = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[screen.entry] as QueueModel
        val t = m.target(SONG_ROW)
        assertNotNull("premise: queue row $SONG_ROW has a sheet target", t)
        val pinned = t!!.pin?.let { k -> runBlocking { fake.library.view().pinned(k, t.id) } } ?: false
        val qg = QueueGeo(page)
        down(qg.top + SONG_ROW * qg.pitch - m.track.q + qg.pitch / 2f)
        step(holdMs)
        settle()
        assertEquals(OverKind.Sheet, stack.overlay?.kind)
        assertEquals(MenuForm.Sheet, menu.form)
        assertEquals(t.title, menu.title)
        assertEquals(sheetItems(t, pinned), menu.items)
        rule.onRoot().performTouchInput { up() }
        settle()
        assertEquals(screen, stack.top)
    }

    private fun quickplayFront(data: QpData) {
        val source = object : QpSource {
            override val changes: Flow<Any> = flowOf(Unit)

            override suspend fun load(tiles: Int): QpData = data

            override suspend fun art(ref: ArtRef, maxSide: Int): ByteArray? = null

            override suspend fun play(item: QpItem) = true
        }
        lateinit var qp: QuickplayState
        installApps(context, APPS)
        val apps = Apps(context, Handler(Looper.getMainLooper()))
        npInline(rule.activity)
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(
                        apps, { source }, home, page, 0, false, {},
                        music = suspend { music },
                        onQuickplay = { qp = it },
                        onMenu = { menu = it },
                    ) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        settle()
        sync()
        val peek = peekHit(home)
        rule.onRoot().performTouchInput {
            down(Offset((peek.x0 + peek.x1) / 2f, (peek.y0 + peek.y1) / 2f))
            up()
        }
        settle()
        settle()
        assertTrue(qp.pan.front && qp.pan.still)
        assertNull(stack.overlay)
    }

    private fun holdTile(data: QpData, i: Int) {
        val r = QpLayout(home, qpTiles(data), 0).rect(i, 0L)
        rule.onRoot().performTouchInput { down(Offset((r.x0 + r.x1) / 2f, (r.y0 + r.y1) / 2f)) }
        step(holdMs - FRAME - 1)
        rule.mainClock.advanceTimeByFrame()
        assertNull(stack.overlay)
        step(1)
        settle()
    }

    @Test
    fun aQuickplayTileInFrontHeldOpensItsSheetTitledWithTheTileTitle() {
        val data = QpData(null, List(TILES) { QpItem(QpKind.Album, it.toLong(), "t$it", null) }, emptyList(), emptyList(), 1L)
        quickplayFront(data)
        holdTile(data, 0)
        assertEquals(OverKind.Sheet, stack.overlay?.kind)
        assertEquals(MenuForm.Sheet, menu.form)
        assertEquals(data.pins.first().title, menu.title)
        assertEquals(UNPIN, menu.items.first())
        rule.onRoot().performTouchInput { up() }
        settle()
        assertEquals(OverKind.Sheet, stack.overlay?.kind)
    }

    @Test
    fun aHistoryTileOfAPinnedItemHeldOffersPinAsItsTileIsNotInPins() {
        val pinned = runBlocking { fake.library.view().page(Listing.Pins, 0, PINS).rows.first { it.kind == Kind.Album } }
        assertTrue("premise: the album is pinned in the library", runBlocking { fake.library.view().pinned(Kind.Album, pinned.id) })
        val other = QpItem(QpKind.Album, pinned.id + 1, "other", null)
        val item = QpItem(QpKind.Album, pinned.id, pinned.title, null)
        val data = QpData(null, listOf(other), listOf(item), emptyList(), 1L)
        quickplayFront(data)
        assertEquals("premise: tile 1 is in History", 1, qpTiles(data).tiles[1].section)
        holdTile(data, 1)
        assertEquals(OverKind.Sheet, stack.overlay?.kind)
        assertEquals(item.title, menu.title)
        assertEquals(PIN, menu.items.first())
    }

    private fun gated(gate: CompletableDeferred<Unit>): MusicSource {
        val lib = fake.library
        val library = object : Library by lib {
            override fun view(generation: Long): LibraryView {
                val v = lib.view(generation)
                return object : LibraryView by v {
                    override suspend fun trackInfo(track: Long): TrackInfo? {
                        gate.await()
                        return v.trackInfo(track)
                    }
                }
            }
        }
        return MusicSource(library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
    }

    private fun infoPicked(gate: CompletableDeferred<Unit>): Overlay {
        songsHub(gated(gate))
        down(rowY(SONG_ROW))
        step(holdMs)
        settle()
        rule.onRoot().performTouchInput { up() }
        settle()
        val o = stack.overlay
        assertEquals(OverKind.Sheet, o?.kind)
        val info = menu.items.indexOf(INFO)
        assertTrue("premise: the row sheet offers info", info >= 0)
        val edge = px(Tok.edge, page.ppu)
        val pitch = px(Tok.settingsPitch, page.ppu)
        rule.onRoot().performTouchInput {
            down(Offset(page.widthPx / 2f, menu.bottomPx - edge - (menu.items.size - info) * pitch + pitch / 2f))
            up()
        }
        settle()
        assertSame("premise: the info pick keeps the row sheet open while the read waits", o, stack.overlay)
        assertFalse(o!!.closing)
        return o
    }

    private fun goneWithNoInfo() {
        var frames = 0
        while (stack.overlay != null) {
            apply()
            rule.mainClock.advanceTimeByFrame()
            assertTrue("the closing row sheet goes and no info sheet replaces it", ++frames < CLOSE_FRAMES)
        }
        assertNull(stack.overlay)
    }

    @Test
    fun anInfoReadThatEndsAfterItsSheetStartedClosingOpensNothing() {
        val gate = CompletableDeferred<Unit>()
        val o = infoPicked(gate)
        assertTrue("premise: the scrim lies above the panel", menu.panelTop > 0)
        sync()
        rule.onRoot().performTouchInput {
            down(Offset(page.widthPx / 2f, menu.panelTop / 2f))
            up()
        }
        var opening = 0
        while (!o.closing) {
            apply()
            rule.mainClock.advanceTimeByFrame()
            sync()
            assertTrue("premise: the scrim tap closes the row sheet", ++opening < MAX_FRAMES)
        }
        assertSame("premise: the row sheet is closing", o, stack.overlay)
        gate.complete(Unit)
        apply()
        rule.mainClock.advanceTimeByFrame()
        apply()
        rule.mainClock.advanceTimeByFrame()
        goneWithNoInfo()
    }

    @Test
    fun anInfoReadThatEndsInTheFrameItsSheetCloseIsQueuedOpensNothing() {
        val gate = CompletableDeferred<Unit>()
        val o = infoPicked(gate)
        rule.runOnUiThread {
            stack.close()
            gate.complete(Unit)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertSame("premise: the close is queued, not yet run", o, stack.overlay)
        assertFalse("premise: the close is queued, not yet run", o.closing)
        goneWithNoInfo()
    }

    private fun pushRest(sc: Screen.Music, kind: MoveKind) {
        rule.runOnUiThread {
            stack.push(sc, kind)
            Snapshot.sendApplyNotifications()
        }
        settle()
        var frames = 0
        while (stack.phase != Phase.Rest) {
            rule.mainClock.advanceTimeByFrame()
            apply()
            assertTrue(++frames < CLOSE_FRAMES)
        }
        settle()
        assertEquals(sc, stack.top)
    }

    private fun pageModel(sc: Screen.Music) = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[sc.entry]

    private fun holdAt(x: Float, y: Float) {
        sync()
        rule.onRoot().performTouchInput { down(Offset(x, y)) }
        step(holdMs + FRAME)
        rule.onRoot().performTouchInput { up() }
        settle()
    }

    private fun onTheHub(page: MusicPage): Screen.Music {
        launcher()
        pushHub()
        settle()
        var frames = 0
        while (stack.phase != Phase.Rest) {
            rule.mainClock.advanceTimeByFrame()
            assertTrue(++frames < MAX_FRAMES)
        }
        val sc = Screen.Music(MusicEntry(stack.entry(), page))
        pushRest(sc, MoveKind.T3)
        return sc
    }

    @Test
    fun anAlbumTrackHeldOpensItsSongSheetWithNoGoToAlbum() {
        val head = runBlocking {
            val v = fake.library.view()
            v.page(Listing.Albums, 0, v.page(Listing.Albums, 0, 0).total).rows.first { (it.count ?: 0) > SONG_ROW }
        }
        val sc = onTheHub(MusicPage.Album(head.id))
        val am = pageModel(sc) as AlbumModel
        val g = AlbumGeo(page)
        holdAt(page.widthPx / 2f, (g.top + SONG_ROW * g.pitch + g.pitch / 2).toFloat())
        assertEquals(OverKind.Sheet, stack.overlay?.kind)
        assertEquals(am.row(SONG_ROW)?.title, menu.title)
        assertFalse("the album page sheet has no go to album", GO_TO_ALBUM in menu.items)
    }

    @Test
    fun theArtistRingsHeldOpenTheArtistSheet() {
        val id = runBlocking {
            val v = fake.library.view()
            v.page(Listing.Artists, 0, v.page(Listing.Artists, 0, 0).total).rows.first { v.page(Listing.ArtistAlbums(it.id), 0, 0).total > 0 }.id
        }
        val sc = onTheHub(MusicPage.Artist(id))
        val am = pageModel(sc) as ArtistModel
        val g = ArtistGeo(page)
        holdAt(g.ringCx(1).toFloat(), g.ringCy.toFloat())
        assertEquals(OverKind.Sheet, stack.overlay?.kind)
        assertEquals(am.name, menu.title)
    }

    @Test
    fun aColumnEntryHeldOpensItsAlbumSheet() {
        val sc = onTheHub(MusicPage.AlbumCol(0))
        val cm = pageModel(sc) as AlbumColModel
        val g = AlbumColGeo(page)
        val t = cm.track
        val r = (t.rowAt(t.q) until cm.count).first { cm.letterAt(it) < 0 && cm.row(it) != null }
        holdAt(page.widthPx / 2f, (g.boxTop + t.topOf(r) - t.q + (t.topOf(r + 1) - t.topOf(r)) / 2).toFloat())
        assertEquals(OverKind.Sheet, stack.overlay?.kind)
        assertEquals(cm.row(r)?.title, menu.title)
    }

    @Test
    fun theSearchQueryRowHeldOpensNoSheet() {
        val sc = onTheHub(MusicPage.Search(QUERY))
        val m = pageModel(sc) as HubModel
        val t = m.pane.track
        holdAt(page.widthPx / 2f, geo.top + (t.topOf(1) - t.q) / 2f)
        assertNull("row 0 takes no hold", stack.overlay)
    }

    companion object {
        private const val APPS = 10
        private const val SETTLE = 1000L
        private const val MAX_FRAMES = 10
        private const val SONG_ROW = 2
        private const val FAR = 3
        private const val MOVE_AT = 300L
        private const val INTO_T2 = 100L
        private const val TILES = 3
        private const val PINS = 10
        private const val CLOSE_FRAMES = 120
        private const val QUERY = "name"
        private const val STAMP = 5000L
        private const val FRAME = 16L
    }
}
