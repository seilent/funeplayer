package net.seilent.funeplayer.launcher.ui

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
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
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.Dpi
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Edges
import net.seilent.funekit.kit.Menu
import net.seilent.funekit.kit.MenuForm
import net.seilent.funekit.kit.RowKind
import net.seilent.funekit.kit.chromeOf
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.motion.Overlay
import net.seilent.funekit.kit.np.NpLayout
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.Row
import net.seilent.funekit.fake.FakeSet
import net.seilent.funekit.screens.music.overlay.ADD
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.npInline
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funeplayer.launcher.Prefs
import net.seilent.funeplayer.ui.settings.Look
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.album.albumChrome
import net.seilent.funekit.screens.music.headerWord
import net.seilent.funekit.screens.music.hub.HUB_ARTISTS
import net.seilent.funekit.screens.music.hub.HUB_SONGS
import net.seilent.funekit.screens.music.hub.HubGeo
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funekit.screens.music.hub.SEARCH_PIVOTS
import net.seilent.funekit.screens.music.hub.rowModel
import net.seilent.funekit.screens.music.lists.viewChrome
import net.seilent.funekit.screens.music.pivots
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class LauncherHeldTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val window = Window(240, 320, 35, none, none, none, none, none)
    private val home = scale(window, Nav.None, Surface.Home)
    private val page = scale(window, Nav.None, Surface.Page)
    private val fake = frozenFake(FakeSet.Demo)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
    private lateinit var stack: PageStack<Screen>
    private lateinit var menu: Menu
    private var roots = 0

    private fun launcher(home: Scale = this.home, page: Scale = this.page, music: MusicSource? = null) {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.addCallback(rule.activity) { roots++ } }
        val apps = Apps(RuntimeEnvironment.getApplication(), Handler(Looper.getMainLooper()))
        npInline(rule.activity)
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(apps, { null }, home, page, 0, false, {}, music = music?.let { m -> suspend { m } }, onMenu = { menu = it }) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }

    private fun gesturesOn() {
        Prefs.of(rule.activity).write(mapOf(Look.GESTURES to "on"))
    }

    private fun header(word: String = DRAWER, pivots: List<String> = emptyList()): Edges {
        val fonts = createFontFamilyResolver(RuntimeEnvironment.getApplication())
        val d = Density(1f)
        return chromeOf(TextMeasurer(fonts, d, LayoutDirection.Ltr), fonts, page, d, word, pivots, null).headerBox()
    }

    private fun apply() = rule.runOnUiThread { Snapshot.sendApplyNotifications() }

    private fun settle() {
        apply()
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        apply()
        rule.mainClock.advanceTimeBy(FRAME)
    }

    private fun pushAndRest(screen: Screen.Music, kind: MoveKind) {
        rule.runOnUiThread {
            stack.push(screen, kind)
            Snapshot.sendApplyNotifications()
        }
        settle()
        var frames = 0
        while (stack.phase != Phase.Rest) {
            rule.mainClock.advanceTimeByFrame()
            assertTrue(++frames < SETTLE / FRAME)
        }
        assertEquals(screen, stack.top)
    }

    private fun sync() {
        repeat(SYNCS) {
            val d = rule.mainClock.currentTime - SystemClock.uptimeMillis()
            if (d > 0) ShadowSystemClock.advanceBy(Duration.ofMillis(d))
            if (d < 0) rule.mainClock.advanceTimeBy(-d, ignoreFrameDuration = true)
        }
        assertEquals(rule.mainClock.currentTime, SystemClock.uptimeMillis())
    }

    private fun step(ms: Long) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
        rule.mainClock.advanceTimeBy(ms, ignoreFrameDuration = true)
        apply()
        sync()
    }

    private fun songsHub(): Screen.Music {
        launcher(music = music)
        val screen = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        pushAndRest(screen, MoveKind.T2)
        val m = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[screen.entry] as HubModel
        rule.runOnUiThread { m.select(HUB_SONGS) }
        settle()
        assertEquals(RowKind.Item, m.rowModel(HUB_SONGS, SONG_ROW)?.kind)
        return screen
    }

    private fun rowSheet(): Overlay {
        sync()
        val y = HubGeo(page).top + SONG_ROW * ROW + ROW / 2f
        rule.onRoot().performTouchInput { down(Offset(TAP_X, y)) }
        sync()
        step(Tok.input_keyHoldMs.toLong())
        step(FRAME)
        rule.onRoot().performTouchInput { up() }
        sync()
        var frames = 0
        while (stack.overlay == null) {
            step(FRAME)
            rule.waitForIdle()
            assertTrue(++frames < SETTLE / FRAME)
        }
        val o = stack.overlay!!
        assertEquals(OverKind.Sheet, o.kind)
        return o
    }

    private fun intoRise(o: Overlay): Long {
        val t = o.start + RISE_MS
        assertTrue(t > rule.mainClock.currentTime)
        step(t - rule.mainClock.currentTime)
        assertTrue(o.moving(t))
        assertFalse(o.closing)
        return t
    }

    private fun risingTop(o: Overlay, t: Long): Int {
        assertEquals(MenuForm.Sheet, menu.form)
        assertTrue(menu.panelTop >= 0)
        val h = menu.bottomPx - menu.panelTop
        return menu.panelTop + (o.sheet(t).dy * h).roundToInt()
    }

    private fun nowPlaying(): Screen.Music {
        launcher(music = music)
        runBlocking { fake.player.play(Listing.Songs, fake.library.generation.value, 0, 0) }
        val np = Screen.Music(MusicEntry(stack.entry(), MusicPage.NowPlaying))
        pushAndRest(np, MoveKind.T7)
        return np
    }

    @Test
    fun aBandSwipeInDuringTheDrawerPushReversesItOnce() {
        gesturesOn()
        launcher()
        rule.runOnIdle {
            stack.push(Screen.Drawer, MoveKind.T2w)
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeBy(START)
        assertEquals(Phase.Exit, stack.phase)
        rule.onRoot().performTouchInput {
            down(Offset(4f, 160f))
            moveTo(Offset(40f, 160f))
            moveTo(Offset(90f, 162f))
            up()
        }
        rule.mainClock.advanceTimeBy(FRAME)
        assertTrue(stack.move.reversed)
        assertEquals(Phase.Enter, stack.phase)
        assertTrue(stack.pages.isEmpty())
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        assertEquals(Phase.Rest, stack.phase)
        assertTrue(stack.pages.isEmpty())
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.runOnIdle { assertEquals(1, roots) }
    }

    @Test
    fun aBandSwipeInHeldPastTheKeyHoldLandsTheDrawerPushAndPopsItOnce() {
        gesturesOn()
        launcher()
        rule.runOnIdle {
            stack.push(Screen.Drawer, MoveKind.T2w)
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeBy(START)
        assertEquals(Phase.Exit, stack.phase)
        rule.onRoot().performTouchInput { down(Offset(4f, 160f)) }
        assertNotNull(stack.held)
        rule.mainClock.advanceTimeBy(HOLD, ignoreFrameDuration = true)
        rule.mainClock.advanceTimeBy(FRAME)
        assertNull(stack.held)
        assertEquals(Phase.Rest, stack.phase)
        assertEquals(listOf(Screen.Drawer), stack.pages.toList())
        rule.onRoot().performTouchInput {
            moveTo(Offset(40f, 160f))
            moveTo(Offset(90f, 162f))
            up()
        }
        rule.runOnUiThread { Snapshot.sendApplyNotifications() }
        rule.mainClock.advanceTimeBy(START)
        assertEquals(Phase.Exit, stack.phase)
        assertEquals(true, stack.turn?.popping)
        assertEquals(Screen.Drawer, stack.turn?.from)
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        assertEquals(Phase.Rest, stack.phase)
        assertTrue(stack.pages.isEmpty())
        assertEquals(0, roots)
    }

    @Test
    fun withGesturesOffABandDownDuringTheDrawerPushHoldsNoBand() {
        launcher()
        rule.runOnIdle {
            stack.push(Screen.Drawer, MoveKind.T2w)
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeBy(START)
        assertEquals(Phase.Exit, stack.phase)
        rule.onRoot().performTouchInput { down(Offset(4f, 160f)) }
        assertNull("an edge band down with GESTURES off holds no band", stack.held)
        rule.onRoot().performTouchInput { up() }
    }

    @Test
    fun aTapOnTheLeavingDrawersHeaderWordIsHeldAndLandsThePopOnce() {
        launcher()
        rule.runOnIdle { stack.pages.add(Screen.Drawer) }
        rule.mainClock.advanceTimeBy(START)
        rule.runOnIdle { stack.back { MoveKind.T4n } }
        rule.mainClock.advanceTimeBy(START)
        assertEquals(Phase.Exit, stack.phase)
        assertEquals(true, stack.turn?.popping)
        val b = header()
        val at = Offset((b.x0 + b.x1) / 2f, (b.y0 + b.y1) / 2f)
        rule.onRoot().performTouchInput { down(at) }
        assertTrue(stack.held?.target == true)
        assertEquals(Phase.Exit, stack.phase)
        rule.onRoot().performTouchInput { up() }
        assertNull(stack.held)
        rule.mainClock.advanceTimeBy(FRAME)
        assertEquals(Phase.Rest, stack.phase)
        assertTrue(stack.pages.isEmpty())
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        assertEquals(Phase.Rest, stack.phase)
        assertTrue(stack.pages.isEmpty())
        assertEquals(0, roots)
    }

    @Test
    @Config(qualifiers = "w1080dp-h2160dp-mdpi")
    fun onTheP2160PageABandSwipeInFromTheTouchBandReversesTheDrawerPush() {
        val w = Window(1080, 2160, 35, none, none, none, none, none, Dpi(403.411f, 403.411f, 440, 1080, 2160, 1, 1080, 2160))
        val p2160 = scale(w, Nav.None, Surface.Page)
        assertTrue(px(Tok.gesture_edge, p2160.stdPpu) < 60)
        assertTrue(px(Tok.gesture_edge, p2160.touchPpu) > 60)
        gesturesOn()
        launcher(scale(w, Nav.None, Surface.Home), p2160)
        rule.runOnIdle {
            stack.push(Screen.Drawer, MoveKind.T2w)
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeBy(START)
        assertEquals(Phase.Exit, stack.phase)
        rule.onRoot().performTouchInput {
            down(Offset(60f, 1000f))
            moveTo(Offset(200f, 1000f))
            moveTo(Offset(400f, 1004f))
            up()
        }
        rule.mainClock.advanceTimeBy(FRAME)
        assertTrue(stack.move.reversed)
        assertEquals(Phase.Enter, stack.phase)
        assertTrue(stack.pages.isEmpty())
    }

    @Test
    fun aDownAboveTheRisingSheetWithItsUpInTheSlopClosesIt() {
        val hub = songsHub()
        val o = rowSheet()
        intoRise(o)
        val now = rule.mainClock.currentTime
        assertTrue("premise: the sheet is rising at $now", o.moving(now))
        val top = risingTop(o, now)
        val y = (menu.panelTop + top) / 2
        assertTrue("premise: y $y is inside the settled panel from ${menu.panelTop}", y >= menu.panelTop)
        assertTrue("premise: y $y is at least $DRIFT_PX px above the rising top $top", top - y >= DRIFT_PX)
        rule.onRoot().performTouchInput { down(Offset(TAP_X, y.toFloat())) }
        assertTrue(stack.held?.target == true)
        rule.onRoot().performTouchInput { up() }
        assertNull(stack.held)
        sync()
        step(FRAME)
        assertSame(o, stack.overlay)
        assertTrue(o.closing)
        step(SETTLE)
        assertNull(stack.overlay)
        assertEquals(hub, stack.top)
        assertEquals(Phase.Rest, stack.phase)
        assertEquals(0, roots)
    }

    @Test
    fun aDownOnAnItemDuringTheSheetRiseLandsItAndTheItemActs() {
        val hub = songsHub()
        val o = rowSheet()
        val t = intoRise(o)
        assertTrue("premise: the sheet is rising", o.moving(rule.mainClock.currentTime))
        val i = menu.items.indexOf(ADD)
        val pitch = px(Tok.settingsPitch, page.ppu)
        val edge = px(Tok.edge, page.ppu)
        val rows = (menu.bottomPx - menu.panelTop - 2 * edge) / pitch
        assertTrue("premise: add is row $i of the $rows rows the sheet shows of ${menu.items.size}, ppu ${page.ppu}, pitch $pitch, edge $edge, panel ${menu.panelTop} to ${menu.bottomPx}", i in 0 until rows)
        val y = menu.bottomPx - edge - (rows - i) * pitch + pitch / 2
        val top = risingTop(o, t)
        assertTrue("premise: y $y is below the rising panel top $top, ${t - o.start} ms into the rise", y >= top)
        rule.onRoot().performTouchInput { down(Offset(TAP_X, y.toFloat())) }
        assertNull(stack.held)
        assertFalse("the down lands the rise", o.moving(rule.mainClock.currentTime))
        assertEquals("and presses the item under it", i, menu.pressed)
        rule.onRoot().performTouchInput { up() }
        sync()
        step(SETTLE)
        assertNull("the item acts: add closes the sheet", stack.overlay)
        assertEquals(hub, stack.top)
        assertEquals(0, roots)
    }

    @Test
    fun aDownOnNowPlayingsBackRingDuringTheQueuePushReversesItOnce() {
        val np = nowPlaying()
        rule.runOnUiThread {
            stack.push(Screen.Music(MusicEntry(stack.entry(), MusicPage.Queue)), MoveKind.T3)
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeBy(START)
        assertEquals(Phase.Exit, stack.phase)
        assertEquals(np, stack.turn?.from)
        assertEquals(false, stack.turn?.popping)
        val g = NpLayout(page)
        rule.onRoot().performTouchInput { down(Offset(g.backCx.toFloat(), g.backCy.toFloat())) }
        assertTrue(stack.held?.target == true)
        rule.onRoot().performTouchInput { up() }
        assertNull(stack.held)
        rule.mainClock.advanceTimeBy(FRAME)
        assertTrue(stack.move.reversed)
        assertEquals(Phase.Enter, stack.phase)
        assertEquals(listOf<Screen>(np), stack.pages.toList())
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        assertEquals(Phase.Rest, stack.phase)
        assertEquals(listOf<Screen>(np), stack.pages.toList())
        assertEquals(0, roots)
    }

    @Test
    fun aSecondTapOnTheLeavingQueuesHeaderWordLandsThePopAndBacksFromNowPlaying() {
        val np = nowPlaying()
        val queue = Screen.Music(MusicEntry(stack.entry(), MusicPage.Queue))
        pushAndRest(queue, MoveKind.T3)
        val b = header(MusicPage.Queue.headerWord ?: "", MusicPage.Queue.pivots)
        val at = Offset((b.x0 + b.x1) / 2f, (b.y0 + b.y1) / 2f)
        rule.onRoot().performTouchInput {
            down(at)
            up()
        }
        rule.mainClock.advanceTimeBy(START)
        assertEquals(Phase.Exit, stack.phase)
        assertEquals(true, stack.turn?.popping)
        assertEquals(MoveKind.T4, stack.turn?.kind)
        assertEquals(queue, stack.turn?.from)
        rule.onRoot().performTouchInput { down(at) }
        assertTrue(stack.held?.target == true)
        assertEquals(Phase.Exit, stack.phase)
        assertEquals(queue, stack.turn?.from)
        rule.onRoot().performTouchInput { up() }
        assertNull(stack.held)
        rule.mainClock.advanceTimeBy(FRAME)
        assertFalse(queue in stack.pages)
        assertEquals(np, stack.turn?.from)
        assertEquals(true, stack.turn?.popping)
        assertEquals(MoveKind.T8, stack.turn?.kind)
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        assertEquals(Phase.Rest, stack.phase)
        assertTrue(stack.pages.isEmpty())
        assertEquals(0, roots)
    }

    @Test
    fun aHeldTapOnTheLeavingQueuesHeaderWordAfterAnAndroidBackLandsThePopAndBacksNoFurther() {
        val np = nowPlaying()
        val queue = Screen.Music(MusicEntry(stack.entry(), MusicPage.Queue))
        pushAndRest(queue, MoveKind.T3)
        rule.runOnUiThread {
            stack.back(true) { MoveKind.T4 }
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeBy(START)
        assertEquals(Phase.Exit, stack.phase)
        assertEquals(true, stack.turn?.popping)
        assertEquals(queue, stack.turn?.from)
        val b = header(MusicPage.Queue.headerWord ?: "", MusicPage.Queue.pivots)
        val at = Offset((b.x0 + b.x1) / 2f, (b.y0 + b.y1) / 2f)
        rule.onRoot().performTouchInput { down(at) }
        assertEquals(true, stack.held?.dev)
        rule.onRoot().performTouchInput { up() }
        assertNull(stack.held)
        rule.mainClock.advanceTimeBy(FRAME)
        assertFalse(queue in stack.pages)
        assertEquals(listOf<Screen>(np), stack.pages.toList())
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        assertEquals(Phase.Rest, stack.phase)
        assertEquals(listOf<Screen>(np), stack.pages.toList())
        assertEquals(0, roots)
    }

    private fun leavingQueueAfterAndroidBack(): Pair<Screen.Music, Offset> {
        val np = nowPlaying()
        val queue = Screen.Music(MusicEntry(stack.entry(), MusicPage.Queue))
        pushAndRest(queue, MoveKind.T3)
        rule.runOnUiThread {
            stack.back(true) { MoveKind.T4 }
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeBy(START)
        assertEquals(Phase.Exit, stack.phase)
        assertEquals(true, stack.turn?.popping)
        assertEquals(queue, stack.turn?.from)
        val b = header(MusicPage.Queue.headerWord ?: "", MusicPage.Queue.pivots)
        return np to Offset((b.x0 + b.x1) / 2f, (b.y0 + b.y1) / 2f)
    }

    private fun touchEvent(action: Int, down: Long, t: Long, path: List<Offset>) {
        val v = rule.activity.findViewById<View>(android.R.id.content)
        val e = MotionEvent.obtain(down, t, action, path[0].x, path[0].y, 0)
        path.drop(1).forEachIndexed { i, p -> e.addBatch(t + (i + 1) * FRAME, p.x, p.y, 1f, 1f, 0) }
        rule.runOnUiThread { v.dispatchTouchEvent(e) }
        e.recycle()
    }

    private fun skippedNothing(np: Screen.Music, track: Long?) {
        rule.mainClock.advanceTimeBy(FRAME)
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        apply()
        rule.mainClock.advanceTimeBy(FRAME)
        assertEquals(Phase.Rest, stack.phase)
        assertEquals(listOf<Screen>(np), stack.pages.toList())
        assertEquals(track, fake.player.state.value.track)
        assertEquals(0, fake.player.state.value.index)
        assertEquals(0, roots)
    }

    @Test
    fun aDragOutOfTheSlopFromTheLeavingQueuesHeaderWordAfterAnAndroidBackSkipsNothing() {
        val (np, at) = leavingQueueAfterAndroidBack()
        val track = fake.player.state.value.track
        assertNotNull(track)
        rule.onRoot().performTouchInput { down(at) }
        assertEquals(true, stack.held?.dev)
        val far = page.widthPx * DRAG_FRACTION
        assertTrue("premise: the drag passes the swipe distance", far > px(Tok.gesture_swipe, page.touchPpu))
        rule.onRoot().performTouchInput {
            repeat(DRAG_STEPS) { moveBy(Offset(-far / DRAG_STEPS, 0f), delayMillis = FRAME) }
            up()
        }
        assertNull(stack.held)
        skippedNothing(np, track)
    }

    @Test
    fun anUpOutsideTheSlopFromTheLeavingQueuesHeaderWordAfterAnAndroidBackSkipsNothing() {
        val (np, at) = leavingQueueAfterAndroidBack()
        val track = fake.player.state.value.track
        assertNotNull(track)
        val t0 = SystemClock.uptimeMillis()
        touchEvent(MotionEvent.ACTION_DOWN, t0, t0, listOf(at))
        assertEquals(true, stack.held?.dev)
        val far = page.widthPx * DRAG_FRACTION
        assertTrue("premise: the up passes the swipe distance", far > px(Tok.gesture_swipe, page.touchPpu))
        touchEvent(MotionEvent.ACTION_UP, t0, t0 + FRAME, List(DRAG_STEPS) { i -> Offset(at.x - far * (i + 1) / DRAG_STEPS, at.y) })
        assertNull(stack.held)
        skippedNothing(np, track)
    }

    private fun firstId(l: Listing): Long = runBlocking { fake.library.view().page(l, 0, 1).rows.first().id }

    private fun hubAtRest(): Screen.Music {
        launcher(music = music)
        val hub = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        pushAndRest(hub, MoveKind.T2)
        return hub
    }

    private fun albumBox(): Edges {
        val fonts = createFontFamilyResolver(RuntimeEnvironment.getApplication())
        val d = Density(1f)
        return albumChrome(TextMeasurer(fonts, d, LayoutDirection.Ltr), fonts, page, d, null).headerBox()
    }

    private fun inside(b: Edges): Offset {
        val x0 = maxOf(b.x0, 0)
        val x1 = minOf(b.x1, page.widthPx)
        assertTrue("premise: the box reaches the screen", x1 > x0)
        return Offset((x0 + x1) / 2f, (b.y0 + b.y1) / 2f)
    }

    private fun pushFrom(from: Screen.Music, to: Screen.Music) {
        rule.runOnUiThread {
            stack.push(to, MoveKind.T3)
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeBy(DOWN_AT)
        assertEquals(Phase.Exit, stack.phase)
        assertEquals(from, stack.turn?.from)
        assertEquals(false, stack.turn?.popping)
    }

    private fun reversedByTheLeavingHeader(from: Screen.Music, to: Screen.Music, b: Edges) {
        pushFrom(from, to)
        rule.onRoot().performTouchInput { down(inside(b)) }
        assertTrue(stack.held?.target == true)
        rule.mainClock.advanceTimeBy(UP_AFTER)
        rule.onRoot().performTouchInput { up() }
        assertNull(stack.held)
        rule.mainClock.advanceTimeBy(FRAME)
        assertTrue(stack.move.reversed)
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        assertEquals(Phase.Rest, stack.phase)
        assertEquals(from, stack.top)
        assertFalse(to in stack.pages)
        assertEquals(0, roots)
    }

    private fun poppedThroughTheLeavingBox(under: Screen.Music, from: Screen.Music, b: Edges, kind: MoveKind = MoveKind.T4m) {
        rule.runOnUiThread {
            stack.back { kind }
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeBy(START)
        assertEquals(Phase.Exit, stack.phase)
        assertEquals(true, stack.turn?.popping)
        assertEquals(from, stack.turn?.from)
        rule.onRoot().performTouchInput { down(inside(b)) }
        assertTrue(stack.held?.target == true)
        rule.onRoot().performTouchInput { up() }
        assertNull(stack.held)
        rule.mainClock.advanceTimeBy(FRAME)
        assertFalse(from in stack.pages)
        assertEquals(under, stack.turn?.from)
        assertEquals(true, stack.turn?.popping)
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        assertEquals(Phase.Rest, stack.phase)
        assertTrue(stack.pages.isEmpty())
        assertEquals(0, roots)
    }

    private fun playlistsAtRest(): Screen.Music {
        launcher(music = music)
        val lists = Screen.Music(MusicEntry(stack.entry(), MusicPage.Playlists))
        pushAndRest(lists, MoveKind.T2)
        return lists
    }

    @Test
    fun aTapOnTheLeavingPlaylistViewsHeaderLandsItsPopAndPopsThePlaylists() {
        val lists = playlistsAtRest()
        val l = runBlocking { fake.library.view().page(Listing.Playlists, 0, 1).rows.first() }
        val view = Screen.Music(MusicEntry(stack.entry(), MusicPage.ListView(Listing.PlaylistTracks(l.id)), head = Row(l.id, Kind.Playlist, l.title, "", null, writable = l.writable)))
        pushAndRest(view, MoveKind.T3)
        val fonts = createFontFamilyResolver(RuntimeEnvironment.getApplication())
        val d = Density(1f)
        poppedThroughTheLeavingBox(lists, view, viewChrome(TextMeasurer(fonts, d, LayoutDirection.Ltr), fonts, page, d, null, l.title).headerBox(), MoveKind.T4)
    }

    @Test
    fun aTapOnTheLeavingPlaylistsHeaderDuringItsPopLandsIt() {
        playlistsAtRest()
        rule.runOnUiThread {
            stack.back { MoveKind.T4h }
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeBy(START)
        assertEquals(Phase.Exit, stack.phase)
        assertEquals(true, stack.turn?.popping)
        rule.onRoot().performTouchInput { down(inside(header(MusicPage.Playlists.headerWord ?: "", MusicPage.Playlists.pivots))) }
        assertTrue("the leaving Playlists header is a held target", stack.held?.target == true)
        rule.onRoot().performTouchInput { up() }
        assertNull(stack.held)
        rule.mainClock.advanceTimeBy(FRAME)
        assertEquals(Phase.Rest, stack.phase)
        assertTrue(stack.pages.isEmpty())
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        assertTrue(stack.pages.isEmpty())
        assertEquals(0, roots)
    }

    @Test
    fun aTapOnTheLeavingSearchHeaderDuringItsPopLandsItAndPopsTheHub() {
        val hub = hubAtRest()
        val search = Screen.Music(MusicEntry(stack.entry(), MusicPage.Search("")))
        pushAndRest(search, MoveKind.T3)
        poppedThroughTheLeavingBox(hub, search, header(MusicPage.Search("").headerWord ?: "", SEARCH_PIVOTS), MoveKind.T4)
    }

    @Test
    fun aTapOnTheHubHeaderDuringTheArtistPushReversesItOnce() {
        val hub = hubAtRest()
        val artist = Screen.Music(MusicEntry(stack.entry(), MusicPage.Artist(firstId(Listing.Artists))))
        reversedByTheLeavingHeader(hub, artist, header(MusicPage.Hub.headerWord ?: "", MusicPage.Hub.pivots))
    }

    @Test
    fun theHubHeaderHeldPastTheKeyHoldLandsTheArtistPushAndItsUpPopsItOnce() {
        val hub = hubAtRest()
        val artist = Screen.Music(MusicEntry(stack.entry(), MusicPage.Artist(firstId(Listing.Artists))))
        pushFrom(hub, artist)
        rule.onRoot().performTouchInput { down(inside(header(MusicPage.Hub.headerWord ?: "", MusicPage.Hub.pivots))) }
        assertTrue(stack.held?.target == true)
        rule.mainClock.advanceTimeBy(PAST_HOLD - DOWN_AT, ignoreFrameDuration = true)
        rule.mainClock.advanceTimeBy(FRAME)
        assertNull(stack.held)
        assertEquals(Phase.Rest, stack.phase)
        assertEquals(artist, stack.top)
        rule.onRoot().performTouchInput { up() }
        apply()
        rule.mainClock.advanceTimeBy(START)
        assertEquals(true, stack.turn?.popping)
        assertEquals(artist, stack.turn?.from)
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        assertEquals(Phase.Rest, stack.phase)
        assertEquals(hub, stack.top)
        assertEquals(0, roots)
    }

    @Test
    fun aTapOnTheArtistHeaderDuringTheAlbumPushReversesItOnce() {
        hubAtRest()
        val id = firstId(Listing.Artists)
        val artist = Screen.Music(MusicEntry(stack.entry(), MusicPage.Artist(id)))
        pushAndRest(artist, MoveKind.T3)
        val album = Screen.Music(MusicEntry(stack.entry(), MusicPage.Album(firstId(Listing.ArtistAlbums(id)))))
        reversedByTheLeavingHeader(artist, album, header(MusicPage.Hub.pivots[HUB_ARTISTS], MusicPage.Artist(0L).pivots))
    }

    @Test
    fun aTapOnTheLeavingAlbumsBoxLandsTheT4mAndPopsTheHub() {
        val hub = hubAtRest()
        val album = Screen.Music(MusicEntry(stack.entry(), MusicPage.Album(firstId(Listing.Albums))))
        pushAndRest(album, MoveKind.T3)
        poppedThroughTheLeavingBox(hub, album, albumBox())
    }

    @Test
    fun aTapOnTheLeavingColumnsAlbumsBoxLandsTheT4mAndPopsTheHub() {
        val hub = hubAtRest()
        val col = Screen.Music(MusicEntry(stack.entry(), MusicPage.AlbumCol(0)))
        pushAndRest(col, MoveKind.T3c)
        poppedThroughTheLeavingBox(hub, col, albumBox())
    }

    companion object {
        private const val FRAME = 16L
        private const val START = 32L
        private const val SETTLE = 1000L
        private const val HOLD = 400L
        private const val RISE_MS = 100L
        private const val SONG_ROW = 2
        private const val ROW = 53
        private const val TAP_X = 120f
        private const val DRIFT_PX = 40
        private const val SYNCS = 4
        private const val DRAG_STEPS = 6
        private const val DRAG_FRACTION = 0.6f
        private const val DOWN_AT = 100L
        private const val UP_AFTER = 50L
        private const val PAST_HOLD = 600L
    }
}
