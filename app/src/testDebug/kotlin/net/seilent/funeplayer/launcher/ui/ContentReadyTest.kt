package net.seilent.funeplayer.launcher.ui

import android.app.Application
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.Dpi
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Roles
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.home.HomeGeo
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.MoveLeg
import net.seilent.funekit.kit.motion.Part
import net.seilent.funekit.kit.motion.Prop
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.rolePx
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.api.Library
import net.seilent.funekit.api.LibraryView
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.Page
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class ContentReadyTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val context: Application = RuntimeEnvironment.getApplication()
    private val none = Insets(0, 0, 0, 0)
    private val a105 = Window(720, 1280, 35, none, none, none, none, none, Dpi(406.4f, 406.4f, 360, 720, 1280, 1, 720, 1280))
    private lateinit var stack: PageStack<Screen>

    private val fake = frozenFake(FakeSet.Demo)
    private val gate = CompletableDeferred<Unit>()
    private val deep = CompletableDeferred<Unit>()
    private val library = object : Library by fake.library {
        override fun view(): LibraryView = gated(fake.library.view())

        override fun view(generation: Long): LibraryView = gated(fake.library.view(generation))
    }

    private fun gated(v: LibraryView): LibraryView = object : LibraryView by v {
        override suspend fun page(listing: Listing, offset: Int, count: Int): Page {
            if (listing == Listing.Albums && count > 0) gate.await()
            if ((listing is Listing.ArtistAlbums || listing is Listing.AlbumTracks) && count > 0) deep.await()
            return v.page(listing, offset, count)
        }
    }

    private fun launcher() {
        installApps(context, APPS)
        val home = scale(a105, Nav.None, Surface.Home)
        val page = scale(a105, Nav.None, Surface.Page)
        val apps = Apps(context, Handler(Looper.getMainLooper()))
        val music = MusicSource(library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(apps, { null }, home, page, 0, false, {}, music = suspend { music }) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }

    private fun frame() {
        rule.runOnUiThread { Snapshot.sendApplyNotifications() }
        rule.mainClock.advanceTimeByFrame()
    }

    private fun tapMusic() {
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
    }

    private fun unheld(e: Long): Float {
        val legs = stack.move.legs.filter { it.part == Part.Content && it.prop == Prop.A }
        val l: MoveLeg = legs.filter { it.delay <= e }.maxByOrNull { it.delay } ?: legs.minBy { it.delay }
        return l.at(e)
    }

    private fun content(q: Prop): MoveLeg = stack.move.legs.single { it.part == Part.Content && it.prop == q }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun aHubOpenedBeforeItsFirstWindowDrawsNoContentUntilItLands() {
        launcher()
        tapMusic()
        var frames = 0
        while (stack.turn == null) {
            frame()
            assertTrue(++frames < MAX_FRAMES)
        }
        assertEquals(MoveKind.T2, stack.turn?.kind)
        val t0 = stack.move.t0
        assertEquals(Tok.motion_t2ContentDelay.toInt(), content(Prop.S).delay)
        assertEquals(Tok.motion_t2FadeDelay.toInt(), content(Prop.A).delay)
        while (stack.clock < t0 + AT) frame()
        assertTrue(stack.move.held(Part.Content))
        val e = (AT - Tok.motion_t2FadeDelay) / Tok.motion_t2Fade
        assertEquals(e, unheld(AT), 1e-4f)
        assertTrue(unheld(AT) > 0f)
        assertEquals(0f, stack.move.at(Part.Content, Prop.A, t0 + AT), 1e-4f)
        assertEquals(0f, stack.move.at(Part.Content, Prop.A, stack.clock), 1e-4f)
        while (stack.clock < t0 + OPEN) frame()
        assertTrue(stack.move.held(Part.Content))
        rule.runOnUiThread { gate.complete(Unit) }
        frames = 0
        while (stack.move.held(Part.Content)) {
            assertNotEquals(Phase.Rest, stack.phase)
            frame()
            assertTrue(++frames < MAX_FRAMES)
        }
        val f = stack.clock
        assertTrue(f >= t0 + OPEN)
        val r = (f - t0 - TAIL).toInt()
        val d = r - Tok.motion_t2ContentDelay.toInt()
        assertTrue(d > 0)
        assertEquals(r, content(Prop.S).delay)
        assertEquals(Tok.motion_t2FadeDelay.toInt() + d, content(Prop.A).delay)
        assertEquals(0f, stack.move.at(Part.Content, Prop.A, f), 1e-4f)
        val full = t0 + (Tok.motion_t2FadeDelay + Tok.motion_t2Fade).toLong() + d
        assertEquals(1f, stack.move.at(Part.Content, Prop.A, full), 1e-4f)
        assertFalse(stack.move.at(Part.Content, Prop.A, full - 1) >= 1f)
    }

    private fun hubAtRest() {
        launcher()
        rule.runOnUiThread {
            gate.complete(Unit)
            stack.push(Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub)), MoveKind.T2)
            Snapshot.sendApplyNotifications()
        }
        var frames = 0
        while (stack.top == null || stack.phase != Phase.Rest) {
            frame()
            assertTrue(++frames < REST_FRAMES)
        }
    }

    private fun heldUntilItsWindow(sc: Screen.Music) {
        rule.runOnUiThread {
            stack.push(sc, MoveKind.T3)
            Snapshot.sendApplyNotifications()
        }
        var frames = 0
        while (stack.turn == null || stack.turn?.to != sc) {
            frame()
            assertTrue(++frames < MAX_FRAMES)
        }
        val t0 = stack.move.t0
        while (stack.clock < t0 + HELD_AT) frame()
        assertTrue("the page holds its content before its window lands", stack.move.held(Part.Content))
        assertEquals(0f, stack.move.at(Part.Content, Prop.A, stack.clock), 1e-4f)
        rule.runOnUiThread { deep.complete(Unit) }
        frames = 0
        while (stack.move.held(Part.Content)) {
            assertNotEquals(Phase.Rest, stack.phase)
            frame()
            assertTrue(++frames < MAX_FRAMES)
        }
        frames = 0
        while (stack.phase != Phase.Rest) {
            frame()
            assertTrue(++frames < REST_FRAMES)
        }
        assertEquals(sc, stack.top)
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun anArtistOpenedBeforeItsAlbumsWindowHoldsItsContentUntilItLands() {
        hubAtRest()
        val id = runBlocking {
            val v = fake.library.view()
            val n = v.page(Listing.Artists, 0, 0).total
            v.page(Listing.Artists, 0, n).rows.first { v.page(Listing.ArtistAlbums(it.id), 0, 0).total > 0 }.id
        }
        heldUntilItsWindow(Screen.Music(MusicEntry(stack.entry(), MusicPage.Artist(id))))
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun anAlbumOpenedBeforeItsTracksWindowHoldsItsContentUntilItLands() {
        hubAtRest()
        val head = runBlocking { fake.library.view().page(Listing.Albums, 0, 1).rows.first() }
        heldUntilItsWindow(Screen.Music(MusicEntry(stack.entry(), MusicPage.Album(head.id), head = head)))
    }

    companion object {
        private const val APPS = 4
        private const val MAX_FRAMES = 20
        private const val AT = 650L
        private const val OPEN = 700L
        private const val TAIL = 17L
        private const val HELD_AT = 200L
        private const val REST_FRAMES = 200
    }
}
