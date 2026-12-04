package net.seilent.funeplayer.launcher.ui

import android.app.Application
import android.graphics.Matrix
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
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
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.JumpGrid
import net.seilent.funekit.kit.chromeOf
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.np.NpLayout
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.stack.InputGate
import net.seilent.funekit.kit.stack.MovePaint
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.kit.touch.ListTouch
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.api.Listing
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.npInline
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funeplayer.launcher.Prefs
import net.seilent.funeplayer.ui.settings.Look
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.HUB_ALBUMS
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.headerWord
import net.seilent.funekit.screens.music.albcol.AlbumColGeo
import net.seilent.funekit.screens.music.albcol.AlbumColModel
import net.seilent.funekit.screens.music.album.AlbumGeo
import net.seilent.funekit.screens.music.hub.HubGeo
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funekit.screens.music.hub.cellAt
import net.seilent.funekit.screens.music.pivots
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class CarryTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val context: Application = RuntimeEnvironment.getApplication()
    private val none = Insets(0, 0, 0, 0)
    private val a105 = Window(720, 1280, 35, none, none, none, none, none, Dpi(406.4f, 406.4f, 360, 720, 1280, 1, 720, 1280))
    private val home = scale(a105, Nav.None, Surface.Home)
    private val page = scale(a105, Nav.None, Surface.Page)
    private val geo = DrawerGeo(page)
    private val gate = InputGate()
    private lateinit var stack: PageStack<Screen>
    private lateinit var move: MovePaint
    private lateinit var drawer: ListTouch
    private lateinit var state: DrawerState
    private val launched = mutableListOf<String>()

    private val fake = frozenFake(FakeSet.Demo)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)

    private fun launcher(apps: Int, label: (Int) -> String = { "A$it" }) {
        if (apps > 0) installApps(context, apps, FIRST, label)
        val a = Apps(context, Handler(Looper.getMainLooper()))
        npInline(rule.activity)
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(
                        a, { null }, home, page, 0, false, {},
                        onLists = { d, st, _ ->
                            drawer = d
                            state = st
                        },
                        music = suspend { music },
                        gate = gate,
                        onMove = { move = it },
                        launch = { app, _ -> launched += app.label },
                    ) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        settle()
    }

    private fun apply() = rule.runOnUiThread { Snapshot.sendApplyNotifications() }

    private fun sync() {
        if (rule.mainClock.currentTime < SystemClock.uptimeMillis()) rule.mainClock.advanceTimeBy(SystemClock.uptimeMillis() - rule.mainClock.currentTime)
        val d = rule.mainClock.currentTime - SystemClock.uptimeMillis()
        if (d > 0) ShadowSystemClock.advanceBy(Duration.ofMillis(d))
    }

    private fun frame() {
        apply()
        rule.mainClock.advanceTimeByFrame()
        sync()
    }

    private fun frames(ms: Long) {
        val end = rule.mainClock.currentTime + ms
        while (rule.mainClock.currentTime < end) frame()
    }

    private fun until(what: String, ok: () -> Boolean) {
        var n = 0
        while (!ok()) {
            frame()
            assertTrue(what, ++n < MAX_FRAMES)
        }
    }

    private fun settle() {
        apply()
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        apply()
        rule.mainClock.advanceTimeByFrame()
        sync()
    }

    private var downAt = 0L

    private fun send(action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downAt = now
        val e = MotionEvent.obtain(downAt, now, action, x, y, 0).also { it.source = InputDevice.SOURCE_TOUCHSCREEN }
        rule.runOnUiThread { gate.touch(e) { rule.activity.dispatchTouchEvent(it) } }
        e.recycle()
        apply()
    }

    private fun step(ms: Long) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
        sync()
    }

    private fun push(screen: Screen, kind: MoveKind) {
        rule.runOnUiThread {
            stack.push(screen, kind)
            Snapshot.sendApplyNotifications()
        }
        until("premise: the push starts") { stack.turn != null && stack.phase != Phase.Rest }
    }

    private fun into(ms: Long) {
        val at = stack.turn?.at ?: rule.mainClock.currentTime
        until("premise: $ms ms into the turn") { stack.clock - at >= ms }
    }

    private fun rowY(r: Int): Float = geo.top + r * geo.pitch + geo.pitch / 2f

    private fun jumpFocus(letter: Int): Int = JumpGrid().also { it.open(state.jump.avail.copyOf(), letter, 0f) }.focus

    @Test
    fun aTapDuringTheDrawerPushLandsItAndOpensTheJumpGridOnTheDividerUnderIt() {
        launcher(B_APPS) { if (it == FIRST) "A$it" else "B$it" }
        push(Screen.Drawer, MoveKind.T2)
        into(TAP_AT)
        val y = rowY(B_ROW)
        val m = move.carry(TAP_X, y, stack.clock)
        if (m != null) {
            val p = floatArrayOf(TAP_X, y)
            m.mapPoints(p)
            assertEquals("the carry keeps y", y, p[1], 0.5f)
            assertTrue("the carried point stays on the divider row", p[1] >= geo.top + B_ROW * geo.pitch && p[1] < geo.top + (B_ROW + 1) * geo.pitch)
        }
        sync()
        send(MotionEvent.ACTION_DOWN, TAP_X, y)
        step(TAP_MS)
        send(MotionEvent.ACTION_UP, TAP_X, y)
        until("the push lands and the jump grid opens") { stack.phase == Phase.Rest && stack.overlay?.kind == OverKind.Jump }
        assertEquals(Screen.Drawer, stack.top)
        assertNotEquals("premise: the a and b letters focus apart", jumpFocus(A_LETTER), jumpFocus(B_LETTER))
        assertEquals(jumpFocus(B_LETTER), state.jump.focus)
    }

    @Test
    fun aDragDuringTheDrawerPushLandsItAndScrollsTheLandedList() {
        launcher(MANY_APPS)
        push(Screen.Drawer, MoveKind.T2)
        into(TAP_AT)
        val slop = px(Tok.touchSlop, page.touchPpu)
        val from = DRAG_FROM
        sync()
        send(MotionEvent.ACTION_DOWN, TAP_X, from)
        var y = from
        while (y > from - DRAG) {
            y -= DRAG_STEP
            frame()
            send(MotionEvent.ACTION_MOVE, TAP_X, y)
        }
        val still = rule.mainClock.currentTime + STILL_MS
        while (rule.mainClock.currentTime < still) {
            frame()
            send(MotionEvent.ACTION_MOVE, TAP_X, y)
        }
        send(MotionEvent.ACTION_UP, TAP_X, y)
        frame()
        assertEquals(Phase.Rest, stack.phase)
        assertEquals(Screen.Drawer, stack.top)
        val px = drawer.px
        assertTrue("the list scrolls by the drag less the slop, $px against slop $slop", px >= DRAG - slop - DRAG_STEP && px <= DRAG - slop)
    }

    @Test
    fun aBandSwipeInDuringTheDrawerPushReversesThePushItself() {
        Prefs.of(rule.activity).write(mapOf(Look.GESTURES to "on"))
        launcher(0)
        push(Screen.Drawer, MoveKind.T2w)
        into(TAP_AT)
        sync()
        send(MotionEvent.ACTION_DOWN, BAND_X, BAND_Y)
        assertNotNull("the band down is held", stack.held)
        frame()
        for (x in listOf(BAND_X2, BAND_X3)) {
            send(MotionEvent.ACTION_MOVE, x, BAND_Y)
            frame()
        }
        send(MotionEvent.ACTION_UP, BAND_X3, BAND_Y)
        frame()
        assertTrue("the T2w itself reversed", stack.move.reversed)
        assertEquals(MoveKind.T2w, stack.turn?.kind)
        assertEquals(Screen.Drawer, stack.turn?.from)
        assertEquals(true, stack.turn?.popping)
        assertEquals(Phase.Enter, stack.phase)
        settle()
        until("the reverse lands") { stack.phase == Phase.Rest }
        assertTrue(stack.pages.isEmpty())
    }

    @Test
    fun aDownOnTheLeavingDrawersHeaderIsHeldAndItsUpBacksOnce() {
        launcher(0)
        val under = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        push(under, MoveKind.T2)
        until("premise: the first hub lands") { stack.phase == Phase.Rest }
        val next = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        push(next, MoveKind.T3)
        until("premise: the second hub lands") { stack.phase == Phase.Rest }
        rule.runOnUiThread { stack.pages.add(Screen.Drawer) }
        frame()
        assertEquals("premise: two hubs under the drawer", listOf(under, next, Screen.Drawer), stack.pages.toList())
        rule.runOnUiThread { stack.back { MoveKind.T4 } }
        until("premise: the pop starts") { stack.phase != Phase.Rest }
        assertEquals(Phase.Exit, stack.phase)
        assertEquals(true, stack.turn?.popping)
        val fonts = createFontFamilyResolver(context)
        val d = Density(1f)
        val b = chromeOf(TextMeasurer(fonts, d, LayoutDirection.Ltr), fonts, page, d, DRAWER, emptyList(), null).headerBox()
        val x = (b.x0 + b.x1) / 2f
        val y = (b.y0 + b.y1) / 2f
        sync()
        send(MotionEvent.ACTION_DOWN, x, y)
        assertTrue("the header down is held", stack.held?.target == true)
        assertEquals(Phase.Exit, stack.phase)
        step(TAP_MS)
        send(MotionEvent.ACTION_UP, x, y)
        frame()
        until("the pops land") { stack.phase == Phase.Rest }
        assertEquals("the held up lands the pop and backs once more", listOf(under), stack.pages.toList())
        assertNull(stack.held)
    }

    @Test
    fun aTapDuringT7LandsItAndActsAtItsOwnPoint() {
        launcher(0)
        runBlocking { fake.player.play(Listing.Songs, fake.library.generation.value, 0, 0) }
        settle()
        val np = Screen.Music(MusicEntry(stack.entry(), MusicPage.NowPlaying))
        push(np, MoveKind.T7)
        into(TAP_AT)
        val g = NpLayout(page)
        val x = g.backCx.toFloat()
        val y = g.backCy.toFloat()
        assertNull("T7 carries no map", move.carry(x, y, stack.clock))
        sync()
        send(MotionEvent.ACTION_DOWN, x, y)
        step(TAP_MS)
        send(MotionEvent.ACTION_UP, x, y)
        until("the back ring tap acts on the landed now playing") { stack.turn?.kind == MoveKind.T8 || (stack.phase == Phase.Rest && np !in stack.pages) }
    }

    @Test
    fun aDownHeldOnAnAlbumsCellDuringTheHubPushOpensItsMenu() {
        launcher(0)
        val screen = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        push(screen, MoveKind.T2)
        val m = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[screen.entry] as HubModel
        assertEquals(HUB_ALBUMS, m.pivot)
        until("premise: the ALBUMS window lands") { m.ready && (m.pane.map?.count ?: 0) > 0 }
        assertTrue("premise: the push still runs", stack.phase != Phase.Rest)
        val hg = HubGeo(page)
        val k = (0 until hg.grid.cols).firstOrNull { (m.cellAt(0, it)?.letter ?: 0) < 0 }
        assertNotNull("premise: the first ALBUMS row holds an album cell", k)
        val p = floatArrayOf(hg.grid.x(k!!) + hg.grid.tile / 2f, hg.top + hg.grid.tile / 2f)
        move.carry(p[0], p[1], stack.clock)?.let { c -> Matrix().also { c.invert(it) }.mapPoints(p) }
        val (x, y) = p
        sync()
        send(MotionEvent.ACTION_DOWN, x, y)
        frames(Tok.input_keyHoldMs.toLong() + HOLD_PAST)
        until("the held cell opens its sheet") { stack.overlay?.kind == OverKind.Sheet }
        send(MotionEvent.ACTION_UP, x, y)
        assertEquals(screen, stack.top)
    }

    @Test
    fun aBandTapThatIsNoBackDuringTheDrawerPushReplaysRawAndLaunchesOnTheLandedDrawer() {
        Prefs.of(rule.activity).write(mapOf(Look.GESTURES to "on"))
        launcher(B_APPS)
        push(Screen.Drawer, MoveKind.T2)
        into(BAND_TAP_AT)
        val y = rowY(APP_ROW)
        val m = move.carry(BAND_TAP_X, y, stack.clock)
        assertNotNull("premise: the T2 rows carry a map", m)
        val p = floatArrayOf(BAND_TAP_X, y)
        m!!.mapPoints(p)
        assertTrue("premise: the carry maps the band tap off the page, x ${p[0]}", p[0] < 0f)
        sync()
        send(MotionEvent.ACTION_DOWN, BAND_TAP_X, y)
        assertNotNull("premise: the band down is held", stack.held)
        step(TAP_MS)
        send(MotionEvent.ACTION_UP, BAND_TAP_X, y)
        until("the push lands") { stack.phase == Phase.Rest }
        until("the replayed tap launches the row under it") { launched.isNotEmpty() }
        frames(SETTLE)
        assertEquals("one launch, of the first app row", listOf("A$FIRST"), launched)
        assertEquals(Screen.Drawer, stack.top)
    }

    @Test
    fun aTargetHeldPastTheHoldTimeGetsItsTapWatchOnTheReplayedDown() {
        launcher(0)
        runBlocking { fake.player.play(Listing.Songs, fake.library.generation.value, 0, 0) }
        settle()
        val np = Screen.Music(MusicEntry(stack.entry(), MusicPage.NowPlaying))
        push(np, MoveKind.T7)
        until("premise: now playing lands") { stack.phase == Phase.Rest }
        push(Screen.Music(MusicEntry(stack.entry(), MusicPage.Queue)), MoveKind.T3)
        until("premise: the queue lands") { stack.phase == Phase.Rest }
        rule.runOnUiThread { stack.back { MoveKind.T4 } }
        until("premise: the pop starts") { stack.phase != Phase.Rest }
        assertEquals(Phase.Exit, stack.phase)
        val fonts = createFontFamilyResolver(context)
        val d = Density(1f)
        val b = chromeOf(TextMeasurer(fonts, d, LayoutDirection.Ltr), fonts, page, d, MusicPage.Queue.headerWord ?: "", MusicPage.Queue.pivots, null).headerBox()
        val x = (maxOf(b.x0, 0) + minOf(b.x1, page.widthPx)) / 2f
        val y = (b.y0 + b.y1) / 2f
        assertTrue("premise: the down lies on the screen and in the header box, x $x in ${b.x0} to ${b.x1}", x >= 0f && x < page.widthPx && x >= b.x0 && x < b.x1)
        val g = NpLayout(page)
        val ux = x / page.stdPpu
        val uy = y / page.stdPpu
        assertTrue("premise: now playing takes no act at ($ux, $uy) u", !g.backHit(ux, uy) && !g.titleHit(ux, uy) && !g.artHit(ux, uy) && !g.markHit(ux, uy) && !g.seekHit(ux, uy) && g.ringHit(ux, uy, NP_RINGS) < 0)
        val model = ViewModelProvider(rule.activity)[LauncherModels::class.java].music.np
        sync()
        send(MotionEvent.ACTION_DOWN, x, y)
        assertTrue("premise: the queue header down is held", stack.held?.target == true)
        assertFalse("premise: now playing, hidden under the pop, takes no down", model.slide.touch)
        frames(Tok.input_keyHoldMs.toLong() + HOLD_PAST)
        assertEquals(Phase.Rest, stack.phase)
        assertEquals("premise: the hold lands the pop onto now playing", listOf(np), stack.pages.toList())
        assertTrue("the replay puts the held down on the landed now playing", model.slide.touch)
        send(MotionEvent.ACTION_UP, x, y)
        until("the up in the slop backs from now playing") { stack.phase == Phase.Rest && stack.pages.isEmpty() }
    }

    private fun hubAtRest(): Pair<Screen.Music, HubModel> {
        launcher(0)
        val hub = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
        push(hub, MoveKind.T2)
        until("premise: the hub rests") { stack.phase == Phase.Rest }
        val m = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[hub.entry] as HubModel
        until("premise: the ALBUMS window lands") { m.ready && (m.pane.map?.count ?: 0) > 0 }
        return hub to m
    }

    private fun tapCarried(x: Float, y: Float) {
        val p = floatArrayOf(x, y)
        move.carry(p[0], p[1], stack.clock)?.let { c -> Matrix().also { c.invert(it) }.mapPoints(p) }
        sync()
        send(MotionEvent.ACTION_DOWN, p[0], p[1])
        step(TAP_MS)
        send(MotionEvent.ACTION_UP, p[0], p[1])
    }

    @Test
    fun aTapDuringTheT3cLandsItAndPushesTheAlbumUnderItOnTheLandedColumn() {
        val (_, h) = hubAtRest()
        val letter = (0 until LETTERS).first { h.pane.map?.has(it) == true }
        val col = Screen.Music(MusicEntry(stack.entry(), MusicPage.AlbumCol(letter)))
        push(col, MoveKind.T3c)
        val cm = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[col.entry] as AlbumColModel
        until("premise: the column window lands") { cm.ready && cm.count > 0 }
        into(TAP_AT)
        assertTrue("premise: the T3c still runs", stack.phase != Phase.Rest)
        val r = (0 until cm.count).first { cm.entry(it).row != null }
        val g = AlbumColGeo(page)
        val album = requireNotNull(cm.entry(r).row).id
        val y = (g.rowTop(cm.track, r) + g.rowTop(cm.track, r + 1)) / 2f
        tapCarried(TAP_X, y)
        until("the tap pushes the album on the landed column") { ((stack.turn?.to ?: stack.top) as? Screen.Music)?.page == MusicPage.Album(album) }
    }

    @Test
    fun aTapDuringTheT3mLandsItAndPlaysTheRowUnderItOnTheLandedAlbum() {
        val (_, h) = hubAtRest()
        val hg = HubGeo(page)
        val k = (0 until hg.grid.cols).first { (h.cellAt(0, it)?.letter ?: 0) < 0 }
        send(MotionEvent.ACTION_DOWN, hg.grid.x(k) + hg.grid.tile / 2f, hg.top + hg.grid.tile / 2f)
        step(TAP_MS)
        send(MotionEvent.ACTION_UP, hg.grid.x(k) + hg.grid.tile / 2f, hg.top + hg.grid.tile / 2f)
        until("premise: the album cell pushes T3m") { stack.turn?.kind == MoveKind.T3m && stack.phase != Phase.Rest }
        into(TAP_AT)
        val g = AlbumGeo(page)
        tapCarried(TAP_X, g.top + g.pitch / 2f)
        until("the tap on the landed album asks the play open") { stack.turn?.kind == MoveKind.T7 }
    }

    companion object {
        private const val SETTLE = 1000L
        private const val MAX_FRAMES = 200
        private const val FIRST = 10
        private const val B_APPS = 6
        private const val MANY_APPS = 30
        private const val B_ROW = 2
        private const val A_LETTER = 1
        private const val B_LETTER = 2
        private const val TAP_AT = 100L
        private const val LETTERS = 38
        private const val TAP_MS = 50L
        private const val TAP_X = 360f
        private const val DRAG_FROM = 1100f
        private const val DRAG = 300
        private const val DRAG_STEP = 10
        private const val BAND_X = 6f
        private const val BAND_X2 = 120f
        private const val BAND_X3 = 270f
        private const val BAND_Y = 480f
        private const val HOLD_PAST = 100L
        private const val STILL_MS = 200L
        private const val APP_ROW = 1
        private const val BAND_TAP_AT = 40L
        private const val BAND_TAP_X = 10f
        private const val NP_RINGS = 3
    }
}
