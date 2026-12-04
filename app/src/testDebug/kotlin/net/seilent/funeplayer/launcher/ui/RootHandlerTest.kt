package net.seilent.funeplayer.launcher.ui

import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.quickplay.QpData
import net.seilent.funekit.kit.quickplay.QpItem
import net.seilent.funekit.kit.quickplay.QpKind
import net.seilent.funekit.kit.quickplay.QpLayout
import net.seilent.funekit.kit.quickplay.QuickplayState
import net.seilent.funekit.kit.quickplay.qpTiles
import net.seilent.funekit.scale
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.screens.host.QpSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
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
class RootHandlerTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val window = Window(240, 320, 35, none, none, none, none, none)
    private val home = scale(window, Nav.None, Surface.Home)
    private val page = scale(window, Nav.None, Surface.Page)
    private var safe by mutableStateOf(true)
    private val quickplays = mutableListOf<QuickplayState>()

    private val source = object : QpSource {
        override val changes: Flow<Any> = emptyFlow()

        override suspend fun load(tiles: Int): QpData = QpData.EMPTY

        override suspend fun art(ref: ArtRef, maxSide: Int): ByteArray? = null

        override suspend fun play(item: QpItem) = true
    }

    private fun launcher() {
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(
                        null, { source }, home, page, 0, safe, {},
                        cover = true,
                        onQuickplay = { if (quickplays.lastOrNull() !== it) quickplays += it },
                    )
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }

    private fun settle() {
        rule.runOnUiThread { Snapshot.sendApplyNotifications() }
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        rule.runOnUiThread { Snapshot.sendApplyNotifications() }
        rule.mainClock.advanceTimeBy(FRAME)
    }

    private fun replaced(): QuickplayState {
        rule.onRoot().performTouchInput {
            down(BLANK)
            up()
        }
        settle()
        assertEquals(1, quickplays.size)
        rule.runOnUiThread { safe = false }
        settle()
        assertEquals(2, quickplays.size)
        assertNotSame(quickplays[0], quickplays[1])
        return quickplays[1]
    }

    private fun items(n: Int, kind: QpKind) = List(n) { QpItem(kind, it.toLong(), "t$it", null) }

    @Test
    fun aDownLandsThePanOfAQuickplayStateMadeAfterTheFirstTouch() {
        launcher()
        val q = replaced()
        var shownAt = 0L
        rule.runOnUiThread {
            shownAt = SystemClock.uptimeMillis()
            q.pan.show(true, shownAt)
        }
        assertTrue(q.pan.moving(shownAt))
        assertEquals(0f, q.pan.at(shownAt), 0f)
        rule.onRoot().performTouchInput { down(BLANK) }
        assertEquals(1f, q.pan.at(shownAt), 0f)
        rule.onRoot().performTouchInput { up() }
    }

    @Test
    fun aDownLandsTheAimOfAQuickplayStateMadeAfterTheFirstTouch() {
        launcher()
        val q = replaced()
        val l = QpLayout(home, qpTiles(QpData(null, items(3, QpKind.Album), items(10, QpKind.Song), items(12, QpKind.Album))), 3)
        rule.runOnUiThread {
            q.focus = l.count - 1
            q.into(l, 0L)
        }
        assertTrue(q.aiming)
        rule.onRoot().performTouchInput { down(BLANK) }
        assertFalse(q.aiming)
        rule.onRoot().performTouchInput { up() }
    }

    private companion object {
        val BLANK = Offset(230f, 310f)
        const val FRAME = 16L
        const val SETTLE = 1000L
    }
}
