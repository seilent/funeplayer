package net.seilent.funeplayer.launcher.ui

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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Menu
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.api.Expired
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Library
import net.seilent.funekit.api.LibraryView
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.TrackIds
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.npInline
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.hub.HubGeo
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funekit.screens.music.hub.SEARCH_SONGS
import net.seilent.funekit.screens.music.overlay.GO_TO_ARTIST
import net.seilent.funekit.screens.music.overlay.PLAY
import net.seilent.funekit.screens.music.overlay.SheetKind
import net.seilent.funekit.screens.music.overlay.SheetTarget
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class GoArtistTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val window = Window(W, H, SDK, none, none, none, none, none)
    private val home = scale(window, Nav.None, Surface.Home)
    private val page = scale(window, Nav.None, Surface.Page)
    private val geo = HubGeo(page)
    private val holdMs = Tok.input_keyHoldMs.toLong()
    private val fake = frozenFake(FakeSet.Demo)
    private var expire = false
    private var gate: CompletableDeferred<Unit>? = null
    private var idsRead = 0

    private fun held(v: LibraryView, generation: Long?): LibraryView = object : LibraryView by v {
        override suspend fun trackIds(track: Long): TrackIds? {
            gate?.await()
            if (expire && generation != null) throw Expired(generation)
            return v.trackIds(track).also { idsRead++ }
        }
    }

    private val library = object : Library by fake.library {
        override fun view(): LibraryView = held(fake.library.view(), null)

        override fun view(generation: Long): LibraryView = held(fake.library.view(generation), generation)
    }
    private val music = MusicSource(library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
    private lateinit var stack: PageStack<Screen>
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

    private fun search(query: String): Pair<Screen.Music, HubModel> {
        val apps = Apps(RuntimeEnvironment.getApplication(), Handler(Looper.getMainLooper()))
        npInline(rule.activity)
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(apps, { null }, home, page, 0, false, {}, music = suspend { music }, onMenu = { menu = it }) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        settle()
        val hub = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        rule.runOnUiThread { stack.push(hub, MoveKind.T2) }
        rest()
        val sc = Screen.Music(MusicEntry(stack.entry(), MusicPage.Search(query)))
        rule.runOnUiThread { stack.push(sc, MoveKind.T3) }
        rest()
        val m = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[sc.entry] as HubModel
        rule.runOnUiThread { m.select(SEARCH_SONGS) }
        settle()
        settle()
        return sc to m
    }

    private fun songs(m: HubModel): List<Pair<Int, SheetTarget>> {
        val map = requireNotNull(m.pane.map)
        return (0 until map.count).mapNotNull { r -> m.target(SEARCH_SONGS, r, 0)?.takeIf { it.kind == SheetKind.Song }?.let { r to it } }
    }

    private fun artists(t: SheetTarget): List<Long> = runBlocking { fake.library.view(t.generation).trackIds(requireNotNull(t.track))?.artists.orEmpty() }

    private fun songWith(m: HubModel, n: Int): Pair<Int, SheetTarget> = songs(m).firstOrNull { artists(it.second).size == n } ?: throw AssertionError("premise: a song of $n artists")

    private fun rowY(m: HubModel, r: Int): Float {
        val t = m.pane.track
        return geo.top + t.topOf(r) - t.q + (t.topOf(r + 1) - t.topOf(r)) / 2f
    }

    private fun tap(x: Float, y: Float) {
        sync()
        rule.onRoot().performTouchInput {
            down(Offset(x, y))
            up()
        }
        apply()
    }

    private fun hold(y: Float) {
        sync()
        rule.onRoot().performTouchInput { down(Offset(X, y)) }
        apply()
        rule.mainClock.advanceTimeBy(holdMs + FRAME, ignoreFrameDuration = true)
        apply()
        rule.onRoot().performTouchInput { up() }
        settle()
        assertTrue("premise: the song sheet is open", stack.overlay?.kind == OverKind.Sheet)
    }

    private fun item(word: String): Float {
        val i = menu.items.indexOf(word)
        assertTrue("premise: the sheet offers $word", i >= 0)
        val pitch = px(Tok.settingsPitch, page.ppu)
        return menu.bottomPx - px(Tok.edge, page.ppu) - (menu.items.size - i) * pitch + pitch / 2f
    }

    private fun artistTop(): MusicPage.Artist? = (stack.top as? Screen.Music)?.page as? MusicPage.Artist

    @Test
    fun oneArtistPushesTheArtistPageWithT3() {
        val (_, m) = search(ONE)
        val (r, t) = songWith(m, 1)
        hold(rowY(m, r))
        tap(X, item(GO_TO_ARTIST))
        var frames = 0
        while (stack.turn == null) {
            frame()
            assertTrue("the pick pushes", ++frames < MAX_FRAMES)
        }
        assertEquals(MoveKind.T3, stack.turn?.kind)
        rest()
        assertEquals(artists(t).single(), artistTop()?.id)
        assertNull(stack.overlay)
    }

    @Test
    fun twoArtistsOpenTheNamesSheetAndAPickPushesThatArtist() {
        val (_, m) = search(TWO)
        val (r, t) = songWith(m, 2)
        val ids = artists(t)
        hold(rowY(m, r))
        tap(X, item(GO_TO_ARTIST))
        settle()
        val names = runBlocking { ids.map { id -> fake.library.view().let { v -> v.page(Listing.Artists, requireNotNull(v.indexOf(Listing.Artists, Kind.Artist, id)), 1).rows.single().title } } }
        assertEquals("the names sheet lists the artists in order", names, menu.items)
        assertEquals(OverKind.Sheet, stack.overlay?.kind)
        tap(X, item(names[1]))
        rest()
        assertEquals(ids[1], artistTop()?.id)
    }

    @Test
    fun aPickBeforeTheNamesSheetSwapsInRunsTheSongSheetsOwnAct() {
        val (_, m) = search(TWO)
        val (r, t) = songWith(m, 2)
        hold(rowY(m, r))
        val play = item(PLAY)
        val d = CompletableDeferred<Unit>()
        gate = d
        val reads = idsRead
        tap(X, item(GO_TO_ARTIST))
        rule.runOnUiThread { d.complete(Unit) }
        rule.mainClock.advanceTimeBy(1, ignoreFrameDuration = true)
        assertTrue("premise: the artist read has landed", idsRead > reads)
        assertTrue("premise: the names sheet has not swapped in", menu.items.contains(GO_TO_ARTIST))
        assertTrue("premise: the names sheet waits for the next stack frame", stack.moving)
        rule.onRoot().performTouchInput {
            down(Offset(X, play))
            up()
        }
        apply()
        assertTrue("premise: the play tap lands before the names sheet swaps in", menu.items.contains(GO_TO_ARTIST))
        gate = null
        rest()
        assertFalse("no artist page from the song sheet's play", stack.pages.any { (it as? Screen.Music)?.page is MusicPage.Artist })
        assertEquals("the song sheet's own play ran", t.track, fake.player.state.value.track)
    }

    @Test
    fun aSheetClosedDuringTheReadPushesNothing() {
        val (sc, m) = search(ONE)
        val rows = songs(m)
        assertTrue("premise: two song rows", rows.size >= 2)
        val (r, _) = songWith(m, 1)
        hold(rowY(m, r))
        val d = CompletableDeferred<Unit>()
        gate = d
        tap(X, item(GO_TO_ARTIST))
        rule.runOnUiThread { stack.close() }
        rest()
        gate = null
        hold(rowY(m, rows.first { it.first != r }.first))
        val other = stack.overlay
        d.complete(Unit)
        rest()
        assertEquals("the read of a closed sheet pushes nothing", sc, stack.top)
        assertTrue("the sheet opened after it stays open", other != null && stack.overlay === other)
    }

    @Test
    fun anExpiredReadClosesTheSheetWithNoPush() {
        val (sc, m) = search(ONE)
        val (r, _) = songWith(m, 1)
        hold(rowY(m, r))
        expire = true
        tap(X, item(GO_TO_ARTIST))
        rest()
        assertNull("the refused read closes the sheet", stack.overlay)
        assertEquals(sc, stack.top)
    }

    private companion object {
        const val W = 720
        const val H = 1280
        const val SDK = 35
        const val FRAME = 16L
        const val SETTLE = 1000L
        const val MAX_FRAMES = 200
        const val X = 360f
        const val ONE = "name"
        const val TWO = "frost"
    }
}
