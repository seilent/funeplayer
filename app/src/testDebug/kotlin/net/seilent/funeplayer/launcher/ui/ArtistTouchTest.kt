package net.seilent.funeplayer.launcher.ui

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.rememberCovers
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.kit.touch.Arbiter
import net.seilent.funekit.kit.touch.Swipes
import net.seilent.funekit.kit.touch.arbiter
import net.seilent.funekit.scale
import net.seilent.funekit.api.Listing
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.artist.ARTIST_ALBUMS
import net.seilent.funekit.screens.music.artist.ARTIST_SONGS
import net.seilent.funekit.screens.music.artist.ArtistLayer
import net.seilent.funekit.screens.music.artist.ArtistModel
import net.seilent.funekit.screens.music.artist.artistDraw
import net.seilent.funekit.screens.music.artist.rememberArtistChrome
import net.seilent.funekit.screens.music.overlay.SheetFrom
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
@Config(sdk = [35])
class ArtistTouchTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val window = Window(240, 320, 35, none, none, none, none, none)
    private val home = scale(window, Nav.None, Surface.Home)
    private val page = scale(window, Nav.None, Surface.Page)
    private val fake = frozenFake(FakeSet.Demo)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
    private lateinit var stack: PageStack<Screen>

    private fun apply() = rule.runOnUiThread { Snapshot.sendApplyNotifications() }

    private fun settle() {
        apply()
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        apply()
        rule.mainClock.advanceTimeBy(FRAME)
    }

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

    private fun artistPage(): ArtistModel {
        val apps = Apps(RuntimeEnvironment.getApplication(), Handler(Looper.getMainLooper()))
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(apps, { null }, home, page, 0, false, {}, music = suspend { music }) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        pushAndRest(Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub)), MoveKind.T2)
        val id = runBlocking {
            val v = fake.library.view()
            val n = v.page(Listing.Artists, 0, 0).total
            v.page(Listing.Artists, 0, n).rows.first { v.page(Listing.ArtistAlbums(it.id), 0, 0).total > 0 }.id
        }
        val artist = Screen.Music(MusicEntry(stack.entry(), MusicPage.Artist(id)))
        pushAndRest(artist, MoveKind.T3)
        val m = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[artist.entry] as ArtistModel
        assertEquals(ARTIST_ALBUMS, m.pivot)
        assertTrue("premise: both panes hold rows", m.panes[ARTIST_ALBUMS].count > 0 && m.panes[ARTIST_SONGS].count > 0)
        return m
    }

    private fun held(sheets: MutableList<SheetTarget>): ArtistModel {
        val id = runBlocking {
            val v = fake.library.view()
            val n = v.page(Listing.Artists, 0, 0).total
            v.page(Listing.Artists, 0, n).rows.first { v.page(Listing.ArtistAlbums(it.id), 0, 0).total > 0 }.id
        }
        val m = ArtistModel(0L, id)
        rule.setContent {
            FuneTheme(page) {
                val a = remember { Arbiter(page) }
                val chrome = rememberArtistChrome(page)
                val tm = rememberTextMeasurer()
                val fonts = LocalFontFamilyResolver.current
                val density = LocalDensity.current
                val covers = rememberCovers()
                val draw = remember(m) { artistDraw(m, page, tm, fonts, density, covers, chrome, Ink.white, true) }
                Box(Modifier.pxSize(page.widthPx, page.heightPx).arbiter(a, Swipes(false, false, false, { false }, { _, _ -> }))) {
                    ArtistLayer(
                        m, draw, chrome, music, a, { 0L },
                        live = true, visible = true, frozen = false, hideFocus = false, snap = 0,
                        onBack = {}, onRing = { true }, onAlbum = {}, onPlay = { true },
                        onSheet = { t ->
                            sheets += t
                            true
                        },
                    )
                }
            }
        }
        rule.waitForIdle()
        assertTrue("premise: the name and the albums loaded", m.name != null && m.panes[ARTIST_ALBUMS].row(0) != null)
        rule.mainClock.autoAdvance = false
        return m
    }

    private fun hold(x: Float, y: Float) {
        rule.onRoot().performTouchInput { down(Offset(x, y)) }
        rule.mainClock.advanceTimeBy(Tok.input_keyHoldMs.toLong(), ignoreFrameDuration = true)
        rule.mainClock.advanceTimeByFrame()
        rule.onRoot().performTouchInput { up() }
        rule.mainClock.advanceTimeByFrame()
    }

    @Test
    fun aHoldOnARingGivesTheArtistSheetAndOffTheRingsNone() {
        val sheets = ArrayList<SheetTarget>()
        val m = held(sheets)
        val g = m.geo!!
        assertEquals("premise: the band's left end lies off every ring", -1, g.ringAt(OFF_RING_X, g.ringCy.toFloat()))
        hold(OFF_RING_X, g.ringCy.toFloat())
        assertEquals("a hold on the ring band off every ring opens nothing", emptyList<SheetTarget>(), sheets)
        hold(g.ringCx(1).toFloat(), g.ringCy.toFloat())
        val t = sheets.single()
        assertEquals(SheetKind.Artist, t.kind)
        assertEquals(m.name, t.title)
        assertEquals(Listing.ArtistTracks(m.id), t.listing)
        assertEquals(SheetFrom.Artist, t.from)
    }

    @Test
    fun aHoldOnAnAlbumRowGivesItsAlbumSheet() {
        val sheets = ArrayList<SheetTarget>()
        val m = held(sheets)
        val g = m.geo!!
        hold(START_X, (g.boxTop + g.albumPitch / 2).toFloat())
        val t = sheets.single()
        val row = m.panes[ARTIST_ALBUMS].row(0)!!
        assertEquals(SheetKind.Album, t.kind)
        assertEquals(Listing.AlbumTracks(row.id), t.listing)
        assertEquals(SheetFrom.Artist, t.from)
    }

    @Test
    fun aShortHorizontalDragMovesThePaneWithTheFingerAndReturnsWithNoSwitch() {
        val m = artistPage()
        rule.onRoot().performTouchInput {
            down(Offset(START_X, Y))
            moveTo(Offset(START_X - SHORT / 2, Y))
            moveTo(Offset(START_X - SHORT, Y))
        }
        apply()
        assertTrue("the pan drags the pane", m.motion.dragging)
        assertTrue("the pane follows the finger left", m.motion.offset < 0f)
        rule.onRoot().performTouchInput { up() }
        settle()
        ShadowSystemClock.advanceBy(Duration.ofMillis(SETTLE))
        assertEquals(ARTIST_ALBUMS, m.pivot)
        assertNull(m.switchAt)
        assertFalse(m.motion.dragging)
        assertEquals(0, m.dragX(SystemClock.uptimeMillis(), page.ppu))
    }

    @Test
    fun aSwipeThatStepsSwitchesToSongsFromTheDragOffset() {
        val m = artistPage()
        rule.onRoot().performTouchInput {
            down(Offset(START_X, Y))
            moveTo(Offset(START_X - LONG / 3, Y))
            moveTo(Offset(START_X - 2 * LONG / 3, Y))
            moveTo(Offset(START_X - LONG, Y))
        }
        apply()
        assertTrue(m.motion.dragging)
        assertTrue(m.motion.offset < 0f)
        rule.onRoot().performTouchInput { up() }
        apply()
        assertEquals(ARTIST_SONGS, m.pivot)
        assertTrue("the switch runs T5", m.switchAt != null)
        assertTrue("T5 starts from the drag offset, not from rest", m.motion.dx(SystemClock.uptimeMillis(), page.ppu) != 0)
    }

    @Test
    fun aDownDuringTheSwitchLandsItAtTheDown() {
        val m = artistPage()
        val t = SystemClock.uptimeMillis()
        rule.runOnUiThread {
            assertTrue(m.switchTo(ARTIST_SONGS, t))
            m.poke()
            Snapshot.sendApplyNotifications()
        }
        assertTrue("premise: T5 runs at the down", m.motion.active(SystemClock.uptimeMillis()))
        rule.onRoot().performTouchInput { down(Offset(START_X, Y)) }
        apply()
        assertNull("the down lands T5", m.switchAt)
        assertFalse(m.motion.active(SystemClock.uptimeMillis()))
        assertEquals(ARTIST_SONGS, m.pivot)
        rule.onRoot().performTouchInput { up() }
    }

    companion object {
        private const val FRAME = 16L
        private const val SETTLE = 1000L
        private const val MAX_FRAMES = 120
        private const val START_X = 150f
        private const val Y = 200f
        private const val SHORT = 40f
        private const val LONG = 120f
        private const val OFF_RING_X = 1f
    }
}
