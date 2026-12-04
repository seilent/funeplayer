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
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.scale
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.HUB_ALBUMS
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.hub.HubGeo
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funekit.screens.music.hub.hubPicked
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
class ColPickTest {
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

    private fun albumsHub(): HubModel {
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
        val hub = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        rule.runOnUiThread {
            stack.push(hub, MoveKind.T2)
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
        val m = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[hub.entry] as HubModel
        assertEquals("premise: the hub opens on ALBUMS", HUB_ALBUMS, m.pivot)
        assertNotNull("premise: the ALBUMS map loaded", m.pane.map)
        return m
    }

    private fun openGrid() {
        val g = HubGeo(page).grid
        rule.onRoot().performTouchInput {
            down(Offset((g.x(0) + g.tile / 2).toFloat(), HubGeo(page).top + CELL_Y))
            up()
        }
        settle()
        assertEquals("premise: the letter cell opens the jump grid", OverKind.Jump, stack.overlay?.kind)
    }

    private fun columns(): Int = stack.pages.count { (it as? Screen.Music)?.page is MusicPage.AlbumCol }

    @Test
    fun anAlbumsJumpPickPushesTheColumnWithT3cOnlyOnceTheGridGoes() {
        val m = albumsHub()
        openGrid()
        val letter = (0 until LETTERS).last { m.pane.map?.has(it) == true }
        rule.runOnUiThread {
            hubPicked(m, letter, SystemClock.uptimeMillis())
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeBy(FRAME)
        assertEquals("nothing is pushed while the grid is up", 0, columns())
        assertEquals(letter, m.colPick)
        rule.runOnUiThread {
            stack.close()
            Snapshot.sendApplyNotifications()
        }
        var frames = 0
        while (columns() == 0) {
            rule.mainClock.advanceTimeByFrame()
            apply()
            assertTrue("the column is pushed after the grid goes", ++frames < SETTLE / FRAME)
        }
        assertEquals(MoveKind.T3c, stack.turn?.kind)
        assertNull("the grid went before the push", stack.overlay)
        assertEquals(MusicPage.AlbumCol(letter), (stack.top as Screen.Music).page)
        settle()
        assertEquals("the column is asked once", 1, columns())
        assertEquals(-1, m.colPick)
    }

    @Test
    fun aGridClosedWithNoPickPushesNothing() {
        val m = albumsHub()
        openGrid()
        rule.runOnUiThread {
            stack.close()
            Snapshot.sendApplyNotifications()
        }
        settle()
        assertNull(stack.overlay)
        assertEquals(0, columns())
        assertEquals(-1, m.colPick)
    }

    companion object {
        private const val FRAME = 16L
        private const val SETTLE = 1000L
        private const val MAX_FRAMES = 120
        private const val CELL_Y = 40f
        private const val LETTERS = 38
    }
}
