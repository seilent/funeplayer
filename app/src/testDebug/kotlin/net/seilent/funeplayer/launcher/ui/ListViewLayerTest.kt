package net.seilent.funeplayer.launcher.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.rememberTextMeasurer
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.rememberChrome
import net.seilent.funekit.kit.rememberCovers
import net.seilent.funekit.kit.touch.Arbiter
import net.seilent.funekit.kit.touch.Swipes
import net.seilent.funekit.kit.touch.arbiter
import net.seilent.funekit.scale
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.Row
import net.seilent.funekit.api.TrackSet
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.hub.HubAct
import net.seilent.funekit.screens.music.lists.ListViewLayer
import net.seilent.funekit.screens.music.lists.ListViewModel
import net.seilent.funekit.screens.music.lists.listViewDraw
import net.seilent.funekit.screens.music.overlay.ADD
import net.seilent.funekit.screens.music.overlay.ADD_TO_PLAYLIST
import net.seilent.funekit.screens.music.overlay.GO_TO_ALBUM
import net.seilent.funekit.screens.music.overlay.GO_TO_ARTIST
import net.seilent.funekit.screens.music.overlay.INFO
import net.seilent.funekit.screens.music.overlay.MOVE_DOWN
import net.seilent.funekit.screens.music.overlay.MOVE_UP
import net.seilent.funekit.screens.music.overlay.PIN
import net.seilent.funekit.screens.music.overlay.PLAY
import net.seilent.funekit.screens.music.overlay.PLAY_NEXT
import net.seilent.funekit.screens.music.overlay.REMOVE
import net.seilent.funekit.screens.music.overlay.SheetFrom
import net.seilent.funekit.screens.music.overlay.SheetKind
import net.seilent.funekit.screens.music.overlay.SheetTarget
import net.seilent.funekit.screens.music.overlay.sheetItems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class ListViewLayerTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val s = scale(Window(W, H, SDK, none, none, none, none, none), Nav.None, Surface.Page)
    private val fake = frozenFake(FakeSet.Demo)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
    private val plays = ArrayList<HubAct.Play>()
    private val sheets = ArrayList<SheetTarget>()

    private fun list(title: String): Row = runBlocking {
        val v = fake.library.view()
        v.page(Listing.Playlists, 0, v.page(Listing.Playlists, 0, 0).total).rows.first { it.title == title }
    }

    private fun view(listing: Listing, head: Row?): ListViewModel {
        val m = ListViewModel(0L, listing).also { it.head = head }
        rule.setContent {
            FuneTheme(s) {
                val a = remember { Arbiter(s) }
                val chrome = rememberChrome(s, m.title, emptyList())
                val tm = rememberTextMeasurer()
                val fonts = LocalFontFamilyResolver.current
                val density = LocalDensity.current
                val covers = rememberCovers()
                val draw = remember(m) { listViewDraw(m, s, tm, fonts, density, covers, Ink.white, true) }
                Box(Modifier.pxSize(s.widthPx, s.heightPx).arbiter(a, Swipes(false, false, false, { false }, { _, _ -> }))) {
                    ListViewLayer(
                        m, draw, chrome, music, a, emptyList(), { 0L },
                        live = true, visible = true, frozen = false, hideFocus = false, snap = 0,
                        onBack = {},
                        onSheet = { t ->
                            sheets += t
                            true
                        },
                        onPlay = { p ->
                            plays += p
                            true
                        },
                    )
                }
            }
        }
        rule.waitForIdle()
        assertTrue("premise: the first window landed", m.ready)
        return m
    }

    private fun y(r: Int): Float = (TOP + r * PITCH + PITCH / 2).toFloat()

    private fun hold(r: Int): SheetTarget {
        rule.onRoot().performTouchInput { down(Offset(X, y(r))) }
        rule.mainClock.advanceTimeBy(Tok.input_keyHoldMs.toLong() + FRAME)
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(1, sheets.size)
        return sheets.removeAt(0)
    }

    @Test
    fun anEditWaitsForTheFingerOnTheViewBeforeItRefreshes() {
        val d = list(DRIVE)
        val m = view(Listing.PlaylistTracks(d.id), d)
        val n = m.total
        rule.onRoot().performTouchInput { down(Offset(X, y(2))) }
        rule.waitForIdle()
        runBlocking {
            val song = fake.library.view().page(Listing.Songs, 0, 1).rows.first().id
            fake.playlists.add(d.id, TrackSet.Ids(listOf(song)))
        }
        rule.waitForIdle()
        assertEquals("a refresh waits while a finger is on the list", n, m.total)
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
        assertEquals("the refresh lands at rest", n + 1, m.total)
    }

    @Test
    fun anEditWaitsForTheViewsFlingBeforeItRefreshes() {
        val id = runBlocking { fake.playlists.create(TrackSet.Listed(Listing.Songs, fake.library.generation.value)) }!!
        val head = list(NEW_LIST)
        assertEquals("premise: the made list is the new one", id, head.id)
        val m = view(Listing.PlaylistTracks(id), head)
        val n = m.total
        rule.mainClock.autoAdvance = false
        rule.onRoot().performTouchInput { swipeUp(startY = H * LOW, endY = H * HIGH, durationMillis = SWIPE_MS) }
        rule.mainClock.advanceTimeBy(FRAME)
        val t = m.pane.lists.single()
        assertTrue("premise: the view flings", t.moving && !t.pressed)
        runBlocking {
            val song = fake.library.view().page(Listing.Songs, 0, 1).rows.first().id
            fake.playlists.add(id, TrackSet.Ids(listOf(song)))
        }
        rule.mainClock.advanceTimeBy(FRAME)
        assertTrue("premise: the fling still runs", t.moving)
        assertEquals("a refresh waits while the list moves", n, m.total)
        var frames = 0
        while (t.moving) {
            rule.mainClock.advanceTimeByFrame()
            assertTrue("the fling ends", ++frames < MAX_FRAMES)
        }
        rule.mainClock.advanceTimeBy(FRAME * SETTLE_FRAMES)
        assertEquals("the refresh lands at rest", n + 1, m.total)
    }

    @Test
    fun aRowPlaysTheListFromItsIndex() {
        val d = list(DRIVE)
        view(Listing.PlaylistTracks(d.id), d)
        rule.onRoot().performTouchInput {
            down(Offset(X, y(2)))
            up()
        }
        rule.waitForIdle()
        assertEquals(listOf(HubAct.Play(Listing.PlaylistTracks(d.id), 2)), plays)
    }

    @Test
    fun aWritableListsEntrySheetEditsAndShowsInfo() {
        val d = list(DRIVE)
        view(Listing.PlaylistTracks(d.id), d)
        val t = hold(0)
        assertEquals(SheetKind.Entry, t.kind)
        assertEquals(SheetFrom.View, t.from)
        assertEquals("the song verbs lead, info and the go rows end (funeOS player/ui/app.cpp App::sheet_target :16060-16080, v0.4.5)", VERBS + listOf(REMOVE, MOVE_DOWN) + GOES, sheetItems(t, false))
        assertEquals(VERBS + listOf(REMOVE, MOVE_UP, MOVE_DOWN) + GOES, sheetItems(hold(1), false))
        assertEquals(emptyList<HubAct.Play>(), plays)
    }

    @Test
    fun aReadOnlyListsEntrySheetTakesNoEdits() {
        val r = runBlocking {
            val v = fake.library.view()
            v.page(Listing.Playlists, 0, v.page(Listing.Playlists, 0, 0).total).rows.first { !it.writable }
        }
        view(Listing.PlaylistTracks(r.id), r)
        assertEquals(VERBS + GOES, sheetItems(hold(0), false))
    }

    @Test
    fun theFavoritesEntrySheetEdits() {
        view(Listing.Favorites, null)
        assertEquals(VERBS + listOf(REMOVE, MOVE_UP, MOVE_DOWN) + GOES, sheetItems(hold(1), false))
    }

    private companion object {
        val VERBS = listOf(PLAY, PLAY_NEXT, ADD, ADD_TO_PLAYLIST, PIN)
        val GOES = listOf(INFO, GO_TO_ALBUM, GO_TO_ARTIST)
        const val LOW = 0.9f
        const val NEW_LIST = "playlist 1"
        const val HIGH = 0.2f
        const val SWIPE_MS = 100L
        const val MAX_FRAMES = 600
        const val SETTLE_FRAMES = 4
        const val W = 720
        const val H = 1280
        const val SDK = 35
        const val TOP = 360
        const val PITCH = 120
        const val X = 360f
        const val FRAME = 32L
        const val DRIVE = "Night Drive"
    }
}
