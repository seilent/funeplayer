package net.seilent.funeplayer.launcher.ui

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
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Chrome
import net.seilent.funekit.kit.chromeOf
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.stack.MoveCtx
import net.seilent.funekit.kit.stack.MovePaint
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.scale
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.headerWord
import net.seilent.funekit.screens.music.pivots
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
class HeaderLitTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val window = Window(W, H, SDK, none, none, none, none, none)
    private val home = scale(window, Nav.None, Surface.Home)
    private val page = scale(window, Nav.None, Surface.Page)
    private val fake = frozenFake(FakeSet.Demo)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
    private lateinit var stack: PageStack<Screen>
    private lateinit var paint: MovePaint
    private lateinit var open: (Boolean) -> Unit

    private fun launcher() {
        val apps = Apps(RuntimeEnvironment.getApplication(), Handler(Looper.getMainLooper()))
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(
                        apps, { null }, home, page, 0, false, {},
                        onLists = { _, _, o -> open = o },
                        music = { music },
                        onMove = { paint = it },
                    ) { stack = it }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun chrome(word: String, pivots: List<String>): Chrome {
        val fonts = createFontFamilyResolver(RuntimeEnvironment.getApplication())
        val d = Density(1f)
        return chromeOf(TextMeasurer(fonts, d, LayoutDirection.Ltr), fonts, page, d, word, pivots, null)
    }

    private fun settle() {
        rule.runOnUiThread { Snapshot.sendApplyNotifications() }
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        rule.waitForIdle()
        assertEquals(Phase.Rest, stack.phase)
    }

    private fun firstMoveFrame(): MoveCtx {
        var frames = 0
        while (stack.turn == null) {
            rule.mainClock.advanceTimeByFrame()
            assertTrue(++frames < MAX_FRAMES)
        }
        return paint.ctx
    }

    private fun tapHeader(c: Chrome): MoveCtx {
        val b = c.headerBox()
        val at = Offset((b.x0 + b.x1) / 2f, b.y0 + (b.y1 - b.y0) / 4f)
        rule.mainClock.autoAdvance = false
        rule.onRoot().performTouchInput {
            down(at)
            up()
        }
        val m = firstMoveFrame()
        rule.mainClock.autoAdvance = true
        return m
    }

    private fun androidBack(): MoveCtx {
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        val m = firstMoveFrame()
        rule.mainClock.autoAdvance = true
        return m
    }

    private fun closes(c: Chrome, reopen: () -> Unit) {
        assertTrue(c.headerAlpha < Tok.alpha_full)
        reopen()
        settle()
        val tapped = tapHeader(c)
        assertEquals(MoveKind.T4h, tapped.kind)
        assertNotNull(tapped.word)
        assertEquals("the tapped header word leaves lit", Tok.alpha_full, tapped.wordLook, 0f)
        settle()
        assertEquals(null, stack.top)
        reopen()
        settle()
        val backed = androidBack()
        assertEquals(MoveKind.T4h, backed.kind)
        assertEquals("the press cleared after the first close", c.headerAlpha, backed.wordLook, 0f)
        settle()
    }

    @Test
    fun aDrawerHeaderTapClosesWithTheWordAtFullAlphaAndTheNextCloseAtTheHeaderAlpha() {
        launcher()
        closes(chrome(DRAWER, emptyList())) { rule.runOnUiThread { open(true) } }
    }

    @Test
    fun aHubHeaderTapClosesWithTheWordAtFullAlphaAndTheNextCloseAtTheHeaderAlpha() {
        launcher()
        closes(chrome(MusicPage.Hub.headerWord ?: "", MusicPage.Hub.pivots)) {
            rule.runOnUiThread { stack.push(Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub)), MoveKind.T2) }
        }
    }

    companion object {
        private const val W = 240
        private const val H = 320
        private const val SDK = 35
        private const val SETTLE = 2000L
        private const val MAX_FRAMES = 20
    }
}
