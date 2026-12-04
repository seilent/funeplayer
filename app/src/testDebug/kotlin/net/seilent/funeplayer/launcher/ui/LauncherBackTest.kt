package net.seilent.funeplayer.launcher.ui

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Roles
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Toast
import net.seilent.funekit.kit.chromeOf
import net.seilent.funekit.kit.home.HomeGeo
import net.seilent.funekit.kit.motion.MoveEnds
import net.seilent.funekit.kit.motion.MoveForms
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.motion.Part
import net.seilent.funekit.kit.np.NpLayout
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.rolePx
import net.seilent.funekit.kit.stack.PageKind
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.PageStackClock
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.kit.stack.Turn
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.api.Listing
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.npInline
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funekit.screens.eq.EqModel
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.host.toastAtTurn
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.PageModels
import net.seilent.funekit.screens.music.headerWord
import net.seilent.funekit.screens.music.pivots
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
@Config(sdk = [35])
class LauncherBackTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val stack = PageStack<Screen>(MoveForms(), { PageKind.Plain }) { MoveEnds() }.also { it.pages.add(Screen.Drawer) }
    private val none = Insets(0, 0, 0, 0)
    private val window = Window(W, H, SDK, none, none, none, none, none)
    private val home = scale(window, Nav.None, Surface.Home)
    private val page = scale(window, Nav.None, Surface.Page)
    private val np = scale(window, Nav.None, Surface.NowPlaying)
    private val fake = frozenFake(FakeSet.Demo)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
    private var ask by mutableLongStateOf(0L)

    @Test
    fun aComposedBackPopsTheDrawerBeforeTheRootCallback() {
        var roots = 0
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.addCallback(rule.activity) { roots++ } }
        rule.setContent { PageStackClock(stack) { MoveKind.T4h } }
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.mainClock.advanceTimeBy(1000, ignoreFrameDuration = true)
        rule.runOnIdle {
            assertTrue(stack.pages.isEmpty())
            assertEquals(0, roots)
            rule.activity.onBackPressedDispatcher.onBackPressed()
        }
        rule.runOnIdle { assertEquals(1, roots) }
    }

    @Test
    fun aWarmHomePressRunsT4nToHome() {
        var homes by mutableIntStateOf(0)
        var landed = 0
        rule.setContent {
            PageStackClock(stack) { MoveKind.T4h }
            WarmHome(homes, stack, { MoveKind.T4n }, { it() }) { landed++ }
        }
        rule.runOnIdle { assertEquals(listOf(Screen.Drawer), stack.pages.toList()) }
        rule.runOnIdle { homes++ }
        rule.mainClock.advanceTimeBy(1000, ignoreFrameDuration = true)
        rule.runOnIdle {
            assertEquals(1, landed)
            assertEquals(MoveKind.T4n, stack.move.kind)
            assertTrue(stack.pages.isEmpty())
            assertEquals(Phase.Rest, stack.phase)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
    fun homeWithAnEditedEntryAsksDiscard() {
        val eqFake = frozenFake(FakeSet.Main)
        runBlocking { eqFake.eq.import(ROOM, AUTOEQ) }
        val src = MusicSource(
            eqFake.library, eqFake.player, eqFake.quickplay, eqFake.favorites, eqFake.playlists, eqFake.lyrics, eqFake.settings, eqFake.eq,
            eqFake.scrobbling, correction = eqFake.correction,
        )
        val w = Window(EQ_W, EQ_H, SDK, none, none, none, none, none)
        val eqHome = scale(w, Nav.None, Surface.Home)
        val eqPage = scale(w, Nav.None, Surface.Page)
        var homes by mutableIntStateOf(0)
        lateinit var pages: PageStack<Screen>
        rule.setContent {
            FuneTheme(eqPage) {
                Box(Modifier.pxSize(eqPage.widthPx, eqPage.heightPx)) {
                    LauncherPages(null, { null }, eqHome, eqPage, homes, false, {}, music = { src }) { pages = it }
                }
            }
        }
        rule.waitForIdle()
        rule.runOnIdle { pages.push(Screen.Eq(pages.entry()), MoveKind.T3) }
        settle()
        val top = requireNotNull(pages.top as? Screen.Paged) { "the top is the eq page" }
        val m = rule.runOnIdle { ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[top.entry] as EqModel }
        val r = rule.runOnIdle { m.rows(m.pivot).indexOfFirst { it.key == "eq:RenamePreset" } }
        assertTrue("premise: the rename row is on the page", r >= 0)
        val y = rule.runOnIdle { px(eqPage.board.page_contentTop, eqPage.ppu) + m.tops(m.pivot)[r] + m.heights(m.pivot)[r] / 2 }
        tap(Offset(EQ_W / 2f, y.toFloat()))
        settle()
        assertEquals("premise: the rename entry is up", OverKind.Keyboard, pages.overlay?.kind)
        rule.onNode(hasSetTextAction()).performTextReplacement(HALL)
        settle()
        rule.runOnIdle { homes++ }
        settle()
        assertEquals("home with an edited entry stays on the page", top, pages.top)
        assertEquals("the entry stays up under its dialog", OverKind.Keyboard, pages.overlay?.kind)
        assertTrue("the dialog holds the entry: its field takes no text", rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty())
        val pitch = px(Tok.settingsPitch, eqPage.ppu)
        sync()
        tap(Offset(EQ_W / 2f, px(Tok.contentTop, eqPage.ppu) + pitch / 2f))
        settle()
        assertNull("its discard runs the home", pages.top)
        assertNull("and cuts the entry", pages.overlay)
        assertEquals("the discard renames nothing", listOf(ROOM), eqFake.eq.view.value.presets)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aSwipeOpensTheDrawerWithT2wAndATapWithT2AndEachClosesAsItOpened() {
        lateinit var pages: PageStack<Screen>
        val apps = Apps(RuntimeEnvironment.getApplication(), Handler(Looper.getMainLooper()))
        npInline(rule.activity)
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(apps, { null }, home, page, 0, false, {}) { pages = it }
                }
            }
        }
        rule.waitForIdle()
        fun opened(kind: MoveKind, back: MoveKind) {
            rule.mainClock.advanceTimeBy(SETTLE)
            rule.waitForIdle()
            assertEquals(kind, pages.move.kind)
            assertEquals(Phase.Rest, pages.phase)
            assertEquals(listOf(Screen.Drawer), pages.pages.toList())
            rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
            rule.mainClock.advanceTimeBy(SETTLE)
            rule.waitForIdle()
            assertEquals(back, pages.move.kind)
            assertEquals(Phase.Rest, pages.phase)
            assertTrue(pages.pages.isEmpty())
        }
        rule.onRoot().performTouchInput { swipeLeft(SWIPE_FROM, SWIPE_TO, SWIPE_MS) }
        opened(MoveKind.T2w, MoveKind.T4n)
        val keys = homeKeys(false)
        val item = keys.indexOf(HomeKey.Apps)
        val em = rolePx(Roles.homeItem, home, home.stdPpu)
        val x = px(Tok.homeTextX, home.stdPpu) + em / 2f
        val y = Math.round(HomeGeo(home, keys.size).baseline(item) * home.stdPpu) - em / 3f
        rule.onRoot().performTouchInput {
            down(Offset(x, y))
            up()
        }
        opened(MoveKind.T2, MoveKind.T4h)
    }

    @Test
    fun aComposedBackFromTheRootHubRunsT4hToHome() {
        val keys = homeKeys(false)
        val s = PageStack<Screen>(MoveForms(), { PageKind.Plain }) { MoveEnds() }
        s.pages.add(Screen.Music(MusicEntry(s.entry(), MusicPage.Hub)))
        rule.setContent { PageStackClock(s) { popKindOf(it, false, keys, PageModels()) } }
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.mainClock.advanceTimeBy(1000, ignoreFrameDuration = true)
        rule.runOnIdle {
            assertEquals(MoveKind.T4h, s.move.kind)
            assertTrue(s.pages.isEmpty())
            assertEquals(Phase.Rest, s.phase)
        }
    }

    @Test
    fun theDrawerPopsT4hAfterAnItemOpenAndT4nElse() {
        fun kind(fromItem: Boolean) = popKindOf(Turn(MoveKind.None, Screen.Drawer, null, popping = true), fromItem, homeKeys(false), PageModels())
        assertEquals(MoveKind.T4h, kind(true))
        assertEquals(MoveKind.T4n, kind(false))
    }

    @Test
    fun aT8PopKeepsTheToastAndTheNextPopHidesIt() {
        val keys = homeKeys(false)
        val models = PageModels()
        val toast = Toast()
        val s = PageStack<Screen>(MoveForms(), { PageKind.Plain }, started = { toastAtTurn(it, toast) }) { MoveEnds() }
        s.pages.add(Screen.Music(MusicEntry(s.entry(), MusicPage.Hub)))
        s.pages.add(Screen.Music(MusicEntry(s.entry(), MusicPage.NowPlaying)))
        toast.show(0L, "artist", "title")
        s.back { popKindOf(it, false, keys, models) }
        s.frame(STEP)
        assertEquals(MoveKind.T8, s.turn?.kind)
        assertTrue(toast.visible(STEP))
        s.touch()
        s.back { popKindOf(it, false, keys, models) }
        s.frame(2 * STEP)
        assertEquals(MoveKind.T4h, s.turn?.kind)
        assertFalse(toast.visible(2 * STEP))
    }

    private fun nowPlaying(): PageStack<Screen> {
        runBlocking {
            val id = fake.library.view().page(Listing.Songs, 0, 1).rows.first().id
            fake.player.play(listOf(id), 0, 0)
        }
        lateinit var s: PageStack<Screen>
        val apps = Apps(RuntimeEnvironment.getApplication(), Handler(Looper.getMainLooper()))
        npInline(rule.activity)
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(apps, { null }, home, page, 0, false, {}, music = { music }, npScale = np, npAsk = ask) { s = it }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        settle()
        rule.runOnUiThread { ask = STAMP }
        settle()
        settle()
        assertTrue(isTop(s, MusicPage.NowPlaying))
        return s
    }

    private fun settle() {
        rule.runOnUiThread { Snapshot.sendApplyNotifications() }
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        rule.runOnUiThread { Snapshot.sendApplyNotifications() }
        rule.mainClock.advanceTimeBy(STEP)
    }

    private fun isTop(s: PageStack<Screen>, p: MusicPage): Boolean = s.phase == Phase.Rest && (s.top as? Screen.Music)?.page == p

    private fun sync() {
        if (rule.mainClock.currentTime < SystemClock.uptimeMillis()) rule.mainClock.advanceTimeBy(SystemClock.uptimeMillis() - rule.mainClock.currentTime)
        val d = rule.mainClock.currentTime - SystemClock.uptimeMillis()
        if (d > 0) ShadowSystemClock.advanceBy(Duration.ofMillis(d))
    }

    private fun tap(at: Offset) {
        rule.onRoot().performTouchInput {
            down(at)
            up()
        }
    }

    private fun turnTo(s: PageStack<Screen>, kind: MoveKind): Turn<Screen> {
        var frames = 0
        while (s.turn?.kind != kind) {
            rule.mainClock.advanceTimeByFrame()
            assertTrue("no $kind within $MAX_FRAMES frames", ++frames < MAX_FRAMES)
        }
        return requireNotNull(s.turn)
    }

    private fun queueFromTitle(s: PageStack<Screen>) {
        val g = NpLayout(np)
        tap(Offset((Tok.npTextX + g.s.w - Tok.edge) / 2f * g.p, (g.titleTopU + g.titleBottomU) / 2f * g.p))
        val t = turnTo(s, MoveKind.T3)
        assertEquals(MusicPage.Queue, (t.to as? Screen.Music)?.page)
        settle()
        assertTrue(isTop(s, MusicPage.Queue))
        assertEquals(MoveKind.T3, s.move.kind)
    }

    private fun poppedToNowPlaying(s: PageStack<Screen>) {
        val t = turnTo(s, MoveKind.T4)
        assertEquals(MusicPage.NowPlaying, (t.to as? Screen.Music)?.page)
        val delay = Tok.motion_npContentDelay.toInt()
        val content = s.move.legs.filter { it.part == Part.Content }
        assertTrue("a T4 to now playing has Content legs", content.isNotEmpty())
        assertTrue("no Content leg starts before motion.npContentDelay: ${content.map { it.delay }}", content.all { it.delay >= delay })
        assertTrue("a Content leg under motion.npContentDelay starts at it: ${content.map { it.delay }}", content.any { it.delay == delay })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aTitleTapOnNowPlayingPushesTheQueueWithT3() {
        queueFromTitle(nowPlaying())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun androidBackPopsTheQueueWithT4WhoseContentWaitsForNowPlaying() {
        val s = nowPlaying()
        queueFromTitle(s)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        poppedToNowPlaying(s)
        settle()
        assertTrue(isTop(s, MusicPage.NowPlaying))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theQueueHeaderWordTapPopsTheQueueWithT4WhoseContentWaitsForNowPlaying() {
        val s = nowPlaying()
        queueFromTitle(s)
        val fonts = createFontFamilyResolver(RuntimeEnvironment.getApplication())
        val d = Density(1f)
        val b = chromeOf(TextMeasurer(fonts, d, LayoutDirection.Ltr), fonts, page, d, MusicPage.Queue.headerWord ?: "", MusicPage.Queue.pivots, null).headerBox()
        tap(Offset((b.x0 + b.x1) / 2f, b.y0 + (b.y1 - b.y0) / 4f))
        poppedToNowPlaying(s)
        settle()
        assertTrue(isTop(s, MusicPage.NowPlaying))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aBackWhileNowPlayingArrivesUnderTheQueuePopLandsItAndPopsWithT8WithNoRetarget() {
        val s = nowPlaying()
        queueFromTitle(s)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        poppedToNowPlaying(s)
        rule.mainClock.advanceTimeBy(Tok.motion_swap.toLong() + STEP)
        rule.runOnIdle {
            assertEquals(Phase.Enter, s.phase)
            assertEquals(MusicPage.NowPlaying, (s.top as? Screen.Music)?.page)
        }
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        val t = turnTo(s, MoveKind.T8)
        assertFalse(t.retarget)
        settle()
        assertTrue(s.pages.isEmpty())
        assertEquals(Phase.Rest, s.phase)
    }

    companion object {
        private const val W = 240
        private const val H = 320
        private const val SDK = 35
        private const val STAMP = 5000L
        private const val MAX_FRAMES = 40
        private const val SETTLE = 1000L
        private const val SWIPE_FROM = 200f
        private const val SWIPE_TO = 40f
        private const val SWIPE_MS = 120L
        private const val STEP = 16L
        private const val EQ_W = 720
        private const val EQ_H = 1280
        private const val ROOM = "Room One"
        private const val HALL = "Hall"
        private const val AUTOEQ = "Preamp: -3 dB\nFilter 1: ON PK Fc 1000 Hz Gain 2 dB Q 1.41\n"
    }
}
