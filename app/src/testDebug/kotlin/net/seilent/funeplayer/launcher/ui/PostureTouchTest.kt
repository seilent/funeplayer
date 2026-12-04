package net.seilent.funeplayer.launcher.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.kit.np.NpLayout
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.scale
import net.seilent.funekit.api.Listing
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.npInline
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.nowplaying.NowPlayingModel
import net.seilent.funekit.screens.music.nowplaying.NpSplit
import net.seilent.funekit.screens.posture.Fold
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1080dp-h2520dp-mdpi")
class PostureTouchTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val w = Window(W, H, SDK, none, none, none, none, none)
    private val np = scale(w, Nav.None, Surface.NowPlaying)
    private val fake = frozenFake(FakeSet.Demo)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
    private var ask by mutableLongStateOf(0L)
    private var split by mutableStateOf<NpSplit?>(null)
    private lateinit var stack: PageStack<Screen>

    private fun splitAt(fold: Fold): NpSplit = NpSplit.of(w, Nav.None, fold, np.left)!!

    private fun launcher() {
        val home = scale(w, Nav.None, Surface.Home)
        val page = scale(w, Nav.None, Surface.Page)
        npInline(rule.activity)
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(
                        null, { null }, home, page, 0, false, {},
                        music = suspend { music },
                        npScale = np,
                        npSplit = split,
                        npAsk = ask,
                    ) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }

    private fun apply() = rule.runOnUiThread { Snapshot.sendApplyNotifications() }

    private fun settle() {
        apply()
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        apply()
        rule.mainClock.advanceTimeBy(FRAME)
    }

    private fun play(n: Int = 1) = runBlocking {
        val ids = fake.library.view().page(Listing.Songs, 0, n).rows.map { it.id }
        fake.player.play(ids, 0, 0)
    }

    private fun model(): NowPlayingModel = ViewModelProvider(rule.activity)[LauncherModels::class.java].music.np

    private fun npEntries(): Int = stack.pages.count { it is Screen.Music && it.page == MusicPage.NowPlaying }

    private fun npOnTop(): Boolean = stack.phase == Phase.Rest && (stack.top as? Screen.Music)?.page == MusicPage.NowPlaying

    private fun openNowPlaying(n: Int = 1) {
        play(n)
        launcher()
        settle()
        rule.runOnUiThread { ask = STAMP }
        settle()
        settle()
        assertTrue(npOnTop())
    }

    private fun tap(x: Float, y: Float) {
        rule.onRoot().performTouchInput {
            down(Offset(x, y))
            up()
        }
        settle()
    }

    @Test
    fun aRingTapInTheLowerHalfActsAndATapInTheFoldBandDoesNothing() {
        openNowPlaying()
        val s = splitAt(Fold(BAND_TOP, BAND_BOTTOM))
        rule.runOnUiThread { split = s }
        settle()
        val l = s.lower
        assertFalse(fake.player.state.value.shuffle)
        tap((l.x + l.g.ringCx(0)).toFloat(), (l.y - l.dy + l.g.ringCy).toFloat())
        assertTrue(fake.player.state.value.shuffle)
        tap(W / 2f, (BAND_TOP + BAND_BOTTOM) / 2f)
        assertTrue(fake.player.state.value.shuffle)
        assertTrue(npOnTop())
        assertEquals(1, npEntries())
    }

    @Test
    fun aFoldChangeDuringAT7LandsTheMove() {
        play()
        launcher()
        settle()
        rule.runOnUiThread { ask = STAMP }
        var frames = 0
        while (!stack.moving && frames < WAIT_FRAMES) {
            apply()
            rule.mainClock.advanceTimeBy(FRAME)
            frames++
        }
        assertTrue(stack.moving)
        rule.runOnUiThread { split = splitAt(Fold(H / 2, H / 2)) }
        apply()
        rule.mainClock.advanceTimeBy(FRAME)
        apply()
        rule.mainClock.advanceTimeBy(FRAME)
        assertFalse(stack.moving)
        assertTrue(npOnTop())
    }

    @Test
    fun aFoldChangeDuringASeekDragCancelsTheSeek() {
        openNowPlaying()
        val s = splitAt(Fold(H / 2, H / 2))
        rule.runOnUiThread { split = s }
        settle()
        val l = s.lower
        val y = l.y - l.dy + l.g.bar.y0 + l.g.ringStroke
        val x0 = (l.x + l.g.artX + l.g.artSide / QUARTER).toFloat()
        val frame = fake.player.state.value.anchor.frame
        rule.onRoot().performTouchInput { down(Offset(x0, y.toFloat())) }
        apply()
        rule.mainClock.advanceTimeBy(FRAME)
        assertTrue(model().seeking)
        rule.onRoot().performTouchInput { moveTo(Offset(x0 + DRAG, y.toFloat())) }
        apply()
        rule.mainClock.advanceTimeBy(FRAME)
        rule.runOnUiThread { split = null }
        apply()
        rule.mainClock.advanceTimeBy(FRAME)
        assertFalse(model().seeking)
        rule.onRoot().performTouchInput { up() }
        settle()
        assertEquals(frame, fake.player.state.value.anchor.frame)
    }

    private fun seekFrame(ms: Long): Long = ms * fake.player.state.value.anchor.rate / MS

    @Test
    fun aSeekInTheLowerHalfTakesTheLowerHalfsGeometry() {
        openNowPlaying()
        val flat = NpLayout(np)
        tap(EDGE, (flat.artY + flat.artSide / HALF).toFloat())
        assertFalse(model().seeking)
        val s = splitAt(Fold(H / 2, H / 2))
        rule.runOnUiThread { split = s }
        settle()
        val l = s.lower
        val d = fake.player.state.value.durationMs
        val y = (l.y - l.dy + l.g.bar.y0 + l.g.ringStroke).toFloat()
        val xt = (l.x + l.g.artX + l.g.artSide / QUARTER).toFloat()
        val tapMs = l.g.seekAt(l.ux(xt), d)
        assertNotEquals(tapMs, flat.seekAt(xt / flat.p, d))
        tap(xt, y)
        assertEquals(seekFrame(tapMs), fake.player.state.value.anchor.frame)
        val x0 = (l.x + l.g.artX + l.g.artSide / HALF).toFloat()
        val x1 = x0 + DRAG
        val dragMs = l.g.seekAt(l.ux(x1), d)
        assertNotEquals(dragMs, flat.seekAt(x1 / flat.p, d))
        rule.onRoot().performTouchInput { down(Offset(x0, y)) }
        apply()
        rule.mainClock.advanceTimeBy(FRAME)
        assertTrue(model().seeking)
        rule.onRoot().performTouchInput { moveTo(Offset(x1, y)) }
        apply()
        rule.mainClock.advanceTimeBy(FRAME)
        rule.onRoot().performTouchInput { up() }
        settle()
        assertEquals(seekFrame(dragMs), fake.player.state.value.anchor.frame)
    }

    @Test
    fun aFoldChangeDuringASlideLandsItAndTheUpSkipsNothing() {
        openNowPlaying(SONGS)
        val s = splitAt(Fold(H / 2, H / 2))
        rule.runOnUiThread { split = s }
        settle()
        val u = s.upper
        val track = fake.player.state.value.track
        val y = (u.y + u.g.artY + u.g.artSide / HALF).toFloat()
        val x0 = (u.x + u.g.artX + u.g.artSide / HALF).toFloat()
        rule.onRoot().performTouchInput { down(Offset(x0, y)) }
        apply()
        rule.mainClock.advanceTimeBy(FRAME)
        for (dx in listOf(SLIDE / HALF, SLIDE)) {
            rule.onRoot().performTouchInput { moveTo(Offset(x0 - dx, y)) }
            apply()
            rule.mainClock.advanceTimeBy(FRAME)
        }
        assertTrue(model().slide.live)
        rule.runOnUiThread { split = null }
        apply()
        rule.mainClock.advanceTimeBy(FRAME)
        assertFalse(model().slide.live)
        rule.onRoot().performTouchInput { up() }
        settle()
        settle()
        assertEquals(track, fake.player.state.value.track)
    }

    @Test
    fun aSlideFromTheArtSkipsToTheNextSong() {
        openNowPlaying(SONGS)
        val flat = NpLayout(np)
        val next = model().shown.nextId
        assertTrue("premise: now playing shows its next song", next != null)
        val y = (flat.artY + flat.artSide / HALF).toFloat()
        val x0 = (flat.artX + flat.artSide / HALF).toFloat()
        rule.onRoot().performTouchInput { down(Offset(x0, y)) }
        apply()
        rule.mainClock.advanceTimeBy(FRAME)
        for (dx in listOf(SLIDE / HALF, SLIDE)) {
            rule.onRoot().performTouchInput { moveTo(Offset(x0 - dx, y)) }
            apply()
            rule.mainClock.advanceTimeBy(FRAME)
        }
        rule.onRoot().performTouchInput { up() }
        settle()
        settle()
        assertEquals(next, fake.player.state.value.track)
        assertEquals(next, model().shown.track)
    }

    @Test
    fun anAskAndAFoldChangeInOneFrameGiveOneNowPlayingEntry() {
        play()
        launcher()
        settle()
        val s = splitAt(Fold(H / 2, H / 2))
        rule.runOnUiThread {
            ask = STAMP
            split = s
        }
        settle()
        settle()
        assertNotNull(stack.top)
        assertTrue(npOnTop())
        assertEquals(1, npEntries())
    }

    private companion object {
        const val W = 1080
        const val H = 2520
        const val SDK = 35
        const val FRAME = 16L
        const val SETTLE = 1000L
        const val STAMP = 5000L
        const val BAND_TOP = 1250
        const val BAND_BOTTOM = 1270
        const val WAIT_FRAMES = 60
        const val QUARTER = 4
        const val DRAG = 120f
        const val HALF = 2
        const val EDGE = 2f
        const val MS = 1000L
        const val SLIDE = 300f
        const val SONGS = 3
    }
}
