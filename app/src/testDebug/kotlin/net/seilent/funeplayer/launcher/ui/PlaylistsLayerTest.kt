package net.seilent.funeplayer.launcher.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.rememberTextMeasurer
import kotlinx.coroutines.CompletableDeferred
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
import net.seilent.funekit.api.Library
import net.seilent.funekit.api.LibraryView
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.Page
import net.seilent.funekit.api.TrackSet
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.hub.HubAct
import net.seilent.funekit.screens.music.lists.PlaylistsGeo
import net.seilent.funekit.screens.music.lists.PlaylistsLayer
import net.seilent.funekit.screens.music.lists.PlaylistsModel
import net.seilent.funekit.screens.music.lists.playlistsDraw
import net.seilent.funekit.screens.music.overlay.SheetFrom
import net.seilent.funekit.screens.music.overlay.SheetTarget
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
class PlaylistsLayerTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val s = scale(Window(W, H, SDK, none, none, none, none, none), Nav.None, Surface.Page)
    private val fake = frozenFake(FakeSet.Demo)
    private var gate: CompletableDeferred<Unit>? = null
    private val frozenNow = mutableStateOf(false)
    private val library = object : Library by fake.library {
        override fun view(): LibraryView = gated(fake.library.view())

        override fun view(generation: Long): LibraryView = gated(fake.library.view(generation))
    }
    private val music = MusicSource(library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
    private val plays = ArrayList<HubAct.Play>()
    private val sheets = ArrayList<SheetTarget>()
    private val opens = ArrayList<Pair<SheetTarget, Int>>()
    private var nows = 0

    private fun gated(v: LibraryView): LibraryView = object : LibraryView by v {
        override suspend fun page(listing: Listing, offset: Int, count: Int): Page {
            if (listing == Listing.Playlists) gate?.await()
            return v.page(listing, offset, count)
        }
    }

    private fun page(ready: Boolean = true): PlaylistsModel {
        val m = PlaylistsModel(0L)
        rule.setContent {
            FuneTheme(s) {
                val a = remember { Arbiter(s) }
                val chrome = rememberChrome(s, "playlists", emptyList())
                val tm = rememberTextMeasurer()
                val fonts = LocalFontFamilyResolver.current
                val density = LocalDensity.current
                val covers = rememberCovers()
                val draw = remember(m) { playlistsDraw(m, s, tm, fonts, density, covers, Ink.white, true) }
                Box(Modifier.pxSize(s.widthPx, s.heightPx).background(Ink.bg).arbiter(a, Swipes(false, false, false, { false }, { _, _ -> }))) {
                    PlaylistsLayer(
                        m, draw, chrome, music, a, emptyList(), { 0L },
                        live = true, visible = true, frozen = frozenNow.value, hideFocus = false, snap = 0,
                        onBack = {},
                        onSheet = { t ->
                            sheets += t
                            true
                        },
                        onNowPlaying = {
                            nows++
                            true
                        },
                        onPlay = { p ->
                            plays += p
                            true
                        },
                        onList = { t, r -> opens += t to r },
                    )
                }
            }
        }
        rule.waitForIdle()
        if (ready) assertTrue("premise: the set loaded", m.ready)
        return m
    }

    private fun y(r: Int): Float = (TOP + r * PITCH + PITCH / 2).toFloat()

    private fun tap(r: Int) {
        rule.onRoot().performTouchInput {
            down(Offset(X, y(r)))
            up()
        }
        rule.waitForIdle()
    }

    @Test
    fun rowZeroOpensNowPlaying() {
        page()
        tap(0)
        assertEquals(1, nows)
        assertEquals(emptyList<HubAct.Play>(), plays)
    }

    @Test
    fun aListRowPlaysTheWholeList() {
        val m = page()
        val r = (2 until m.size).first { (m.rows.list(it)?.count ?: 0) > 0 }
        tap(r)
        assertEquals(listOf(HubAct.Play(Listing.PlaylistTracks(m.rows.list(r)!!.id), -1)), plays)
    }

    @Test
    fun theFavoritesRowPlaysFavoritesWhole() {
        page()
        tap(1)
        assertEquals(listOf(HubAct.Play(Listing.Favorites, -1)), plays)
    }

    @Test
    fun anEmptyListOpensItsPageAndPlaysNothing() {
        val id = runBlocking { fake.playlists.create(TrackSet.Ids(listOf(firstSong()))) }!!
        runBlocking {
            val rev = fake.library.view().page(Listing.PlaylistTracks(id), 0, 1).revision
            fake.playlists.remove(id, 0, rev)
        }
        val m = page()
        val r = (2 until m.size).first { m.rows.list(it)?.id == id }
        assertEquals("premise: the list is empty", 0, m.rows.list(r)?.count ?: 0)
        tap(r)
        assertEquals("the tap opens the list's page from its row (funeOS player/ui/app.cpp App::detail_act :8579-8582, v0.4.5)", listOf(m.target(r) to r), opens)
        assertEquals(Listing.PlaylistTracks(id), opens.single().first.listing)
        assertEquals(emptyList<HubAct.Play>(), plays)
        assertEquals(0, nows)
    }

    @Test
    fun aLongPressOpensTheListsSheetFromThePlaylistsPage() {
        val m = page()
        rule.onRoot().performTouchInput { down(Offset(X, y(2))) }
        rule.mainClock.advanceTimeBy(Tok.input_keyHoldMs.toLong() + FRAME)
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(1, sheets.size)
        assertEquals(Listing.PlaylistTracks(m.rows.list(2)!!.id), sheets[0].listing)
        assertEquals(SheetFrom.Playlists, sheets[0].from)
        assertEquals(emptyList<HubAct.Play>(), plays)
    }

    @Test
    fun aNewListWaitsForTheFingerOnThePageBeforeItLoads() {
        val m = page()
        val n = m.size
        rule.onRoot().performTouchInput { down(Offset(X, y(2))) }
        rule.waitForIdle()
        runBlocking { fake.playlists.create(TrackSet.Ids(listOf(firstSong()))) }
        rule.waitForIdle()
        assertEquals("a reload waits while a finger is on the list", n, m.size)
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
        assertEquals("the reload lands at rest", n + 1, m.size)
    }

    @Test
    fun aNewListWaitsWhileThePageIsFrozen() {
        val m = page()
        val n = m.size
        frozenNow.value = true
        rule.waitForIdle()
        runBlocking { fake.playlists.create(TrackSet.Ids(listOf(firstSong()))) }
        rule.waitForIdle()
        assertEquals("a reload waits while the page is frozen", n, m.size)
        frozenNow.value = false
        rule.waitForIdle()
        assertEquals("the reload lands once the page is live again", n + 1, m.size)
    }

    private fun firstSong(): Long = runBlocking { fake.library.view().page(Listing.Songs, 0, 1).rows.first().id }

    @Test
    fun theCountLineShowsOnceTheSetLoadsAfterTheFirstDraw() {
        val d = CompletableDeferred<Unit>()
        gate = d
        val m = page(ready = false)
        val v = rule.activity.findViewById<View>(android.R.id.content)
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(Canvas(b)) }
        assertTrue("premise: the first draw comes before the set loads", !m.ready)
        rule.runOnUiThread { d.complete(Unit) }
        rule.waitForIdle()
        assertTrue("premise: the set loaded", m.ready && m.count().isNotEmpty())
        rule.mainClock.advanceTimeBy(FRAME)
        rule.runOnUiThread { v.draw(Canvas(b)) }
        val g = PlaylistsGeo(s)
        val ground = b.getPixel(W - 2, g.countBase - 2)
        val inked = (g.x.toInt() until W / 2).any { x -> (g.countBase - INK_ROWS until g.countBase).any { y -> b.getPixel(x, y) != ground } }
        assertTrue("the count line shows once the set loads", inked)
    }

    private companion object {
        const val W = 720
        const val H = 1280
        const val SDK = 35
        const val TOP = 360
        const val PITCH = 165
        const val X = 360f
        const val FRAME = 32L
        const val INK_ROWS = 12
    }
}
