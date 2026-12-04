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
import net.seilent.funekit.Dpi
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.kit.touch.ListTouch
import net.seilent.funekit.scale
import net.seilent.funeplayer.launcher.AppEntry
import net.seilent.funeplayer.launcher.AppModel
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funekit.screens.music.MusicSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

internal class CoastRig(val apps: Int = APPS, private val label: (Int) -> String = { "A$it" }) {
    val rule = createAndroidComposeRule<ComponentActivity>()
    private val context: Application = RuntimeEnvironment.getApplication()
    private val none = Insets(0, 0, 0, 0)
    private val dpi = Dpi(403.411f, 403.411f, 440, 1080, 2160, 1, 1080, 2160)
    private val window = Window(1080, 2160, 34, Insets(0, 66, 0, 0), Insets(0, 0, 0, 66), Insets(82, 0, 82, 0), none, none, dpi)
    val home = scale(window, Nav.Gesture, Surface.Home)
    val page = scale(window, Nav.Gesture, Surface.Page)
    val geo = DrawerGeo(page)
    val rows = drawerRows(AppModel.sorted((FIRST until FIRST + apps).map { AppEntry("com.example.p$it", "com.example.p$it.Main", 0, label(it), 1, 100) }))
    lateinit var stack: PageStack<Screen>
    lateinit var drawer: ListTouch
    lateinit var state: DrawerState
    lateinit var open: (Boolean) -> Unit

    val now: Long get() = rule.mainClock.currentTime

    fun launcher(music: MusicSource? = null) {
        installApps(context, apps, FIRST, label)
        val all = Apps(context, Handler(Looper.getMainLooper()))
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(
                        all, { null }, home, page, 0, false, {},
                        onLists = { d, s, o ->
                            drawer = d
                            state = s
                            open = o
                        },
                        music = music?.let { m -> suspend { m } },
                    ) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }

    fun apply() = rule.runOnUiThread { Snapshot.sendApplyNotifications() }

    fun frame() = rule.mainClock.advanceTimeByFrame()

    fun syncClock() {
        val d = now - SystemClock.uptimeMillis()
        if (d > 0) ShadowSystemClock.advanceBy(Duration.ofMillis(d))
        if (d < 0) rule.mainClock.advanceTimeBy(-d, ignoreFrameDuration = true)
        apply()
        assertEquals(now, SystemClock.uptimeMillis())
    }

    fun settle() {
        apply()
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        apply()
        frame()
    }

    fun openDrawer() {
        rule.runOnUiThread { open(true) }
        settle()
        assertEquals(Phase.Rest, stack.phase)
        assertEquals(Screen.Drawer, stack.top)
        assertEquals(0, drawer.px)
    }

    fun toRow(i: Int) {
        rule.runOnUiThread { drawer.toRow(i) }
        settle()
    }

    fun flick(v: Float, y: Float = page.heightPx * LOW, steps: Int = STEPS) {
        val dy = v * STEP_MS / MS_PER_S
        rule.onRoot().performTouchInput {
            down(Offset(page.widthPx / 2f, y))
            repeat(steps) { moveBy(Offset(0f, -dy), delayMillis = STEP_MS) }
            up()
        }
    }

    fun release(): Long {
        var frames = 0
        while (!drawer.scroll.flinging) {
            frame()
            assertTrue(++frames < MAX_FRAMES)
        }
        return now
    }

    fun back() = rule.runOnUiThread {
        stack.back { MoveKind.T4h }
        Snapshot.sendApplyNotifications()
    }

    fun firstMoveFrame() {
        var frames = 0
        while (stack.turn == null) {
            frame()
            assertTrue(++frames < MAX_FRAMES)
        }
    }

    fun until(t: Long) {
        while (now < t) frame()
    }

    companion object {
        const val APPS = 60
        const val FIRST = 10
        const val SETTLE = 1000L
        const val MAX_FRAMES = 10
        const val STEPS = 10
        const val STEP_MS = 10L
        const val MS_PER_S = 1000f
        const val LOW = 0.9f
    }
}
