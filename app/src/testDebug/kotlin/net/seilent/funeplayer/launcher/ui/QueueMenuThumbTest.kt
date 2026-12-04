package net.seilent.funeplayer.launcher.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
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
import net.seilent.funekit.kit.Menu
import net.seilent.funekit.kit.MenuForm
import net.seilent.funekit.kit.ThumbFade
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.api.Listing
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.npInline
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.overlay.INFO
import net.seilent.funekit.screens.music.queue.QueueGeo
import net.seilent.funekit.screens.music.queue.QueueModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
class QueueMenuThumbTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val context: Application = RuntimeEnvironment.getApplication()
    private val none = Insets(0, 0, 0, 0)
    private val a105 = Window(720, 1280, 35, none, none, none, none, none, Dpi(406.4f, 406.4f, 360, 720, 1280, 1, 720, 1280))
    private val home = scale(a105, Nav.None, Surface.Home)
    private val page: Scale = scale(a105, Nav.None, Surface.Page)
    private val holdMs = Tok.input_keyHoldMs.toLong()
    private lateinit var stack: PageStack<Screen>
    private lateinit var menu: Menu

    private val fake = frozenFake(FakeSet.Demo)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)

    private fun launcher() {
        installApps(context, APPS)
        val apps = Apps(context, Handler(Looper.getMainLooper()))
        npInline(rule.activity)
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(apps, { null }, home, page, 0, false, {}, music = suspend { music }, onMenu = { menu = it }) { stack = it }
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
        rule.mainClock.advanceTimeByFrame()
        sync()
    }

    private fun sync() {
        repeat(SYNCS) {
            val d = rule.mainClock.currentTime - SystemClock.uptimeMillis()
            if (d > 0) ShadowSystemClock.advanceBy(Duration.ofMillis(d))
            if (d < 0) rule.mainClock.advanceTimeBy(-d, ignoreFrameDuration = true)
        }
        assertEquals(rule.mainClock.currentTime, SystemClock.uptimeMillis())
    }

    private fun draw() {
        apply()
        val v = rule.activity.findViewById<View>(android.R.id.content)
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(Canvas(b)) }
    }

    private fun both(ms: Long) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
        rule.mainClock.advanceTimeBy(ms, ignoreFrameDuration = true)
        sync()
    }

    private fun step(ms: Long) {
        apply()
        rule.mainClock.advanceTimeBy(ms, ignoreFrameDuration = true)
        apply()
    }

    private fun queue(): QueueModel {
        val screen = Screen.Music(MusicEntry(stack.entry(), MusicPage.Queue))
        rule.runOnUiThread {
            stack.push(screen, MoveKind.T2)
            Snapshot.sendApplyNotifications()
        }
        settle()
        var frames = 0
        while (stack.phase != Phase.Rest) {
            rule.mainClock.advanceTimeByFrame()
            assertTrue(++frames < MAX_FRAMES)
        }
        settle()
        assertEquals(screen, stack.top)
        return ViewModelProvider(rule.activity)[LauncherModels::class.java].pages[screen.entry] as QueueModel
    }

    private fun released(fade: ThumbFade): Boolean = fade.at(rule.mainClock.currentTime + HOLD + FADE + SETTLE) == 0f

    @Test
    fun aDragOnATallReadOnlySheetOverTheQueueHoldsTheMenuThumbAndItsUpReleasesItAndTheQueues() {
        runBlocking { fake.player.play(Listing.Songs, fake.library.view().generation, 0, 0L) }
        launcher()
        val q = queue()
        val t = q.target(SONG_ROW)
        assertNotNull("premise: queue row $SONG_ROW has a sheet target", t)
        val qg = QueueGeo(page)
        rule.onRoot().performTouchInput { down(Offset(page.widthPx / 2f, qg.top + SONG_ROW * qg.pitch - q.track.q + qg.pitch / 2f)) }
        step(holdMs)
        settle()
        rule.onRoot().performTouchInput { up() }
        settle()
        assertEquals(OverKind.Sheet, stack.overlay?.kind)
        assertFalse(menu.readOnly)
        assertEquals("premise: info is the last item of the row sheet", INFO, menu.items.last())
        val edge = px(Tok.edge, page.ppu)
        val pitch = px(Tok.settingsPitch, page.ppu)
        rule.onRoot().performTouchInput {
            down(Offset(page.widthPx / 2f, menu.bottomPx - edge - pitch / 2f))
            up()
        }
        settle()
        settle()
        assertEquals(OverKind.Sheet, stack.overlay?.kind)
        assertEquals(MenuForm.Sheet, menu.form)
        assertEquals(t!!.title, menu.title)
        assertTrue("premise: the info sheet is read only", menu.readOnly)
        val y0 = (menu.panelTop + menu.bottomPx) / 2f
        rule.onRoot().performTouchInput {
            down(Offset(page.widthPx / 2f, y0))
            repeat(STEPS) { moveBy(Offset(0f, -pitch.toFloat()), delayMillis = STEP_MS) }
        }
        apply()
        rule.mainClock.advanceTimeByFrame()
        sync()
        draw()
        assertTrue("premise: the read only sheet scrolls under the drag", menu.held)
        both(HOLD + FADE + FRAME)
        draw()
        assertTrue("held mid drag", menu.held)
        assertEquals("the held menu thumb does not fade", 1f, menu.fade.at(rule.mainClock.currentTime), 0f)
        assertFalse("the menu fade is not released mid drag", released(menu.fade))
        rule.onRoot().performTouchInput { up() }
        apply()
        rule.mainClock.advanceTimeByFrame()
        assertFalse("the up clears held", menu.held)
        assertTrue("the up releases the menu fade", released(menu.fade))
        assertTrue("the up releases the queue fade", released(q.fade))
    }

    companion object {
        private const val APPS = 10
        private const val SETTLE = 1000L
        private const val MAX_FRAMES = 10
        private const val SONG_ROW = 2
        private const val STEPS = 4
        private const val STEP_MS = 16L
        private const val FRAME = 16L
        private const val SYNCS = 4
        private val HOLD = Tok.scrollbar_hold.toLong()
        private val FADE = Tok.scrollbar_fade.toLong()
    }
}
