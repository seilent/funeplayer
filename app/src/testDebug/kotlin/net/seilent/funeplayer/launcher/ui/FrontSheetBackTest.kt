package net.seilent.funeplayer.launcher.ui

import android.app.Application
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import net.seilent.funekit.Dpi
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.fake.FakeSet
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.quickplay.QpData
import net.seilent.funekit.kit.quickplay.QpItem
import net.seilent.funekit.kit.quickplay.QpKind
import net.seilent.funekit.kit.quickplay.QpLayout
import net.seilent.funekit.kit.quickplay.QuickplayState
import net.seilent.funekit.kit.quickplay.peekHit
import net.seilent.funekit.kit.quickplay.qpTiles
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.scale
import net.seilent.funekit.screens.host.QpSource
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.launcher.Apps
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
class FrontSheetBackTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val context: Application = RuntimeEnvironment.getApplication()
    private val none = Insets(0, 0, 0, 0)
    private val a105 = Window(720, 1280, 35, none, none, none, none, none, Dpi(406.4f, 406.4f, 360, 720, 1280, 1, 720, 1280))
    private val home = scale(a105, Nav.None, Surface.Home)
    private val page: Scale = scale(a105, Nav.None, Surface.Page)
    private val holdMs = Tok.input_keyHoldMs.toLong()
    private lateinit var stack: PageStack<Screen>
    private lateinit var qp: QuickplayState

    private val fake = frozenFake(FakeSet.Demo)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)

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

    private fun quickplayFront(data: QpData) {
        val source = object : QpSource {
            override val changes: Flow<Any> = flowOf(Unit)

            override suspend fun load(tiles: Int): QpData = data

            override suspend fun art(ref: ArtRef, maxSide: Int): ByteArray? = null

            override suspend fun play(item: QpItem) = true
        }
        installApps(context, APPS)
        val apps = Apps(context, Handler(Looper.getMainLooper()))
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(
                        apps, { source }, home, page, 0, false, {},
                        music = suspend { music },
                        onQuickplay = { qp = it },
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
        assertTrue("premise: the pane is in front", qp.pan.front && qp.pan.still)
        assertNull(stack.overlay)
    }

    @Test
    fun aBackOverAFrontTileSheetClosesTheSheet() {
        val data = QpData(null, List(TILES) { QpItem(QpKind.Album, it.toLong(), "t$it", null) }, emptyList(), emptyList(), 1L)
        quickplayFront(data)
        val r = QpLayout(home, qpTiles(data), 0).rect(0, 0L)
        rule.onRoot().performTouchInput { down(Offset((r.x0 + r.x1) / 2f, (r.y0 + r.y1) / 2f)) }
        step(holdMs)
        settle()
        rule.onRoot().performTouchInput { up() }
        settle()
        assertEquals("premise: the held tile's sheet is open over the pane", OverKind.Sheet, stack.overlay?.kind)
        assertTrue("premise: the pane is in front under the sheet", qp.pan.front)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        var frames = 0
        while (stack.overlay != null) {
            apply()
            rule.mainClock.advanceTimeByFrame()
            assertTrue("the back closes the sheet", ++frames < CLOSE_FRAMES)
        }
        settle()
        assertNull(stack.overlay)
        assertNull(stack.top)
        assertTrue("the pane stays in front", qp.pan.front && qp.pan.still)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        assertFalse("a second back closes the pane", qp.pan.front)
    }

    companion object {
        private const val APPS = 10
        private const val SETTLE = 1000L
        private const val TILES = 3
        private const val CLOSE_FRAMES = 120
    }
}
