package net.seilent.funeplayer.launcher.ui

import androidx.activity.ComponentActivity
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
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.kit.Chrome
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.rememberChrome
import net.seilent.funekit.kit.rememberCovers
import net.seilent.funekit.kit.touch.Arbiter
import net.seilent.funekit.kit.touch.Swipes
import net.seilent.funekit.kit.touch.arbiter
import net.seilent.funekit.scale
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.lists.HISTORY_NEW
import net.seilent.funekit.screens.music.lists.HISTORY_RECENT
import net.seilent.funekit.screens.music.lists.HistoryAct
import net.seilent.funekit.screens.music.lists.HistoryLayer
import net.seilent.funekit.screens.music.lists.HistoryModel
import net.seilent.funekit.screens.music.lists.historyDraw
import net.seilent.funekit.screens.music.pivotSwitch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class HistoryLayerTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val s = scale(Window(W, H, SDK, none, none, none, none, none), Nav.None, Surface.Page)
    private val fake = frozenFake(FakeSet.Demo)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
    private val plays = ArrayList<HistoryAct>()
    private val scaleNow = mutableStateOf(s)
    private var chrome: Chrome? = null

    private fun page(): HistoryModel {
        val m = HistoryModel(0L)
        rule.setContent {
            val s = scaleNow.value
            FuneTheme(s) {
                val a = remember(s) { Arbiter(s) }
                val c = rememberChrome(s, "history", listOf("recent", "new")).also { chrome = it }
                val tm = rememberTextMeasurer()
                val fonts = LocalFontFamilyResolver.current
                val density = LocalDensity.current
                val covers = rememberCovers()
                val draw = remember(m, s) { historyDraw(m, s, tm, fonts, density, covers, Ink.white, true) }
                Box(Modifier.pxSize(s.widthPx, s.heightPx).arbiter(a, Swipes(false, false, false, { false }, { _, _ -> }))) {
                    HistoryLayer(
                        m, draw, c, music, a, emptyList(), { 0L },
                        live = true, visible = true, frozen = false, hideFocus = false, snap = 0,
                        onBack = {},
                        onSheet = { true },
                        onPlay = { p ->
                            plays += p
                            true
                        },
                    )
                }
            }
        }
        rule.waitForIdle()
        assertTrue("premise: the panes loaded", m.ready)
        assertTrue("premise: the history holds rows", m.count(0) > 2)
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
    fun theInactivePaneTakesANewScaleWithItsSpot() {
        val m = page()
        val nw = m.panes[HISTORY_NEW]
        rule.runOnUiThread { nw.go(m.count(HISTORY_NEW), px = ROWS_DOWN * PITCH) }
        rule.waitForIdle()
        assertEquals("premise: the inactive pane sits on its row", ROWS_DOWN, nw.track.first)
        scaleNow.value = scale(Window(R1_W, R1_H, SDK, none, none, none, none, none), Nav.None, Surface.Page)
        rule.waitForIdle()
        assertEquals("premise: RECENT stays active", HISTORY_RECENT, m.pivot)
        assertEquals("the inactive pane keeps its row through the scale change", ROWS_DOWN, nw.track.first)
    }

    @Test
    fun aQuickplayChangeWaitsWhileThePivotsSwitch() {
        val m = page()
        val loads = m.loads
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { pivotSwitch(m, chrome!!, HISTORY_NEW, 0L) }
        rule.mainClock.advanceTimeBy(FRAME)
        assertTrue("premise: the pivots switch", m.switching(0L))
        runBlocking {
            val album = fake.library.view().page(Listing.Albums, 0, 1).rows.first().id
            fake.quickplay.pin(Kind.Album, album)
        }
        rule.mainClock.advanceTimeBy(FRAME * WAIT_FRAMES)
        assertEquals("a reload waits while the pivots switch", loads, m.loads)
        rule.runOnUiThread { m.land() }
        rule.mainClock.advanceTimeBy(FRAME * WAIT_FRAMES)
        assertEquals("the reload lands once the switch ends", loads + 1, m.loads)
    }

    @Test
    fun aQuickplayChangeWaitsForTheFingerOnTheListBeforeItReloads() {
        val m = page()
        val loads = m.loads
        rule.onRoot().performTouchInput { down(Offset(X, y(1))) }
        rule.waitForIdle()
        runBlocking {
            val album = fake.library.view().page(Listing.Albums, 0, 1).rows.first().id
            fake.quickplay.pin(Kind.Album, album)
        }
        rule.waitForIdle()
        assertEquals("a reload waits while a finger is on the list", loads, m.loads)
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
        assertEquals("the reload lands at rest", loads + 1, m.loads)
    }

    private fun switchToNew(m: HistoryModel) {
        rule.runOnUiThread { pivotSwitch(m, chrome!!, HISTORY_NEW, 0L) }
        rule.waitForIdle()
        assertTrue("premise: the switch runs", m.motionActive(0L))
    }

    @Test
    fun aRecentRowPlaysItsSongAlone() {
        val m = page()
        tap(1)
        assertEquals(listOf(HistoryAct.Song(m.rows(0)!![1].id)), plays)
    }

    @Test
    fun aNewRowPlaysItsAlbumWhole() {
        val m = page()
        switchToNew(m)
        tap(1)
        assertEquals(listOf(HistoryAct.Album(Listing.AlbumTracks(m.rows(HISTORY_NEW)!![1].id), -1)), plays)
    }

    @Test
    fun aDownDuringTheSwitchLandsIt() {
        val m = page()
        switchToNew(m)
        rule.onRoot().performTouchInput { down(Offset(X, y(0))) }
        rule.waitForIdle()
        assertFalse("a down during T5 lands it", m.motionActive(0L))
        rule.onRoot().performTouchInput { up() }
    }

    private companion object {
        const val WAIT_FRAMES = 4
        const val FRAME = 16L
        const val ROWS_DOWN = 3
        const val R1_W = 480
        const val R1_H = 800
        const val W = 720
        const val H = 1280
        const val SDK = 35
        const val TOP = 360
        const val PITCH = 120
        const val X = 360f
    }
}
