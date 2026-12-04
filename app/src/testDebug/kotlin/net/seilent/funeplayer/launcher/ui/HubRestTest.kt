package net.seilent.funeplayer.launcher.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.rememberTextMeasurer
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.groundBands
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.rememberChrome
import net.seilent.funekit.kit.rememberCovers
import net.seilent.funekit.kit.touch.Arbiter
import net.seilent.funekit.kit.touch.Swipes
import net.seilent.funekit.kit.touch.arbiter
import net.seilent.funekit.scale
import net.seilent.funekit.api.Listing
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.hub.HUB_PLAYLISTS
import net.seilent.funekit.screens.music.hub.HUB_SONGS
import net.seilent.funekit.screens.music.hub.HubLayer
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funekit.screens.music.hub.HubPane
import net.seilent.funekit.screens.music.hub.hubDraw
import net.seilent.funekit.screens.music.pivots
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class HubRestTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val s = scale(Window(V1_W, V1_H, SDK, none, none, none, none, none), Nav.None, Surface.Page)
    private val fake = frozenFake(FakeSet.Main)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
    private var frozen by mutableStateOf(false)
    private var shown by mutableStateOf(true)

    private fun hub(pivot: Int = HUB_SONGS): HubModel {
        val m = HubModel(0L).also { it.select(pivot) }
        rule.setContent {
            FuneTheme(s) {
                val a = remember { Arbiter(s) }
                val chrome = rememberChrome(s, "music", MusicPage.Hub.pivots)
                val tm = rememberTextMeasurer()
                val fonts = LocalFontFamilyResolver.current
                val density = LocalDensity.current
                val covers = rememberCovers()
                val draw = remember(m) { hubDraw(m, s, tm, fonts, density, covers, Ink.white, true) }
                Box(Modifier.pxSize(s.widthPx, s.heightPx).arbiter(a, Swipes(false, false, false, { false }, { _, _ -> }))) {
                    if (shown) HubLayer(
                        m, draw, chrome, music, a, groundBands(s.heightPx, true), { 0L },
                        live = !frozen, visible = !frozen, frozen = frozen, hideFocus = false, snap = 0,
                        onBack = {}, onJump = {},
                    )
                }
            }
        }
        rule.waitForIdle()
        assertTrue((m.pane.map?.count ?: 0) > 0)
        assertEquals(fake.library.generation.value, m.pane.gen)
        return m
    }

    private fun newGeneration(pn: HubPane): Long {
        val old = pn.gen
        rule.runOnUiThread {
            runBlocking { fake.library.removeRoot(fake.library.roots.value.last().uri) }
            Snapshot.sendApplyNotifications()
        }
        assertNotEquals(old, fake.library.generation.value)
        return old
    }

    @Test
    fun underASheetTheHubMigratesOnlyAtTheUncover() {
        val m = hub()
        rule.runOnUiThread { frozen = true }
        rule.waitForIdle()
        val old = newGeneration(m.pane)
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.waitForIdle()
        assertEquals(old, m.pane.gen)
        rule.runOnUiThread { frozen = false }
        rule.waitForIdle()
        assertEquals(fake.library.generation.value, m.pane.gen)
    }

    @Test
    fun aFingerHeldStillOnTheListHoldsTheMigrationUntilItsUp() {
        val m = hub()
        rule.onRoot().performTouchInput { down(Offset(TAP_X, LOW)) }
        rule.waitForIdle()
        assertTrue(m.lists[HUB_SONGS].pressed)
        val old = newGeneration(m.pane)
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.waitForIdle()
        assertEquals(old, m.pane.gen)
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(fake.library.generation.value, m.pane.gen)
    }

    @Test
    fun aFlingHoldsTheMigrationUntilTheListRests() {
        val m = hub()
        rule.mainClock.autoAdvance = false
        rule.onRoot().performTouchInput {
            down(Offset(TAP_X, LOW))
            repeat(STEPS) { moveBy(Offset(0f, -STEP_PX), delayMillis = STEP_MS) }
            up()
        }
        rule.mainClock.advanceTimeBy(FRAME * 3)
        val list = m.lists[HUB_SONGS]
        assertTrue(list.moving)
        val old = newGeneration(m.pane)
        var frames = 0
        while (list.moving) {
            rule.mainClock.advanceTimeByFrame()
            if (list.moving) assertEquals(old, m.pane.gen)
            assertTrue(++frames < MAX_FRAMES)
        }
        assertTrue(frames > 0)
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.runOnUiThread { Snapshot.sendApplyNotifications() }
        rule.mainClock.advanceTimeBy(FRAME * 3)
        assertEquals(fake.library.generation.value, m.pane.gen)
    }

    @Test
    fun aHeartToggledWhileTheHubIsAwayShowsInTheFavoritesCountAtTheNextRest() {
        val m = hub(HUB_PLAYLISTS)
        val pn = m.panes[HUB_PLAYLISTS]
        val before = pn.favorites
        rule.runOnUiThread { shown = false }
        rule.waitForIdle()
        rule.runOnUiThread {
            runBlocking {
                val v = fake.library.view()
                val favs = v.page(Listing.Favorites, 0, 100).rows.map { it.id }.toSet()
                val song = v.page(Listing.Songs, 0, 20).rows.first { it.id !in favs }
                fake.favorites.toggle(song.id)
            }
            Snapshot.sendApplyNotifications()
        }
        rule.runOnUiThread { shown = true }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.waitForIdle()
        assertEquals(before + 1, pn.favorites)
    }

    companion object {
        private const val SDK = 35
        private const val V1_W = 240
        private const val V1_H = 320
        private const val TAP_X = 120f
        private const val LOW = 290f
        private const val STEPS = 10
        private const val STEP_PX = 16f
        private const val STEP_MS = 10L
        private const val FRAME = 16L
        private const val SETTLE = 1000L
        private const val MAX_FRAMES = 600
    }
}
