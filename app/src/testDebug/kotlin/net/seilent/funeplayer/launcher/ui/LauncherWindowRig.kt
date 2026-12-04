package net.seilent.funeplayer.launcher.ui

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsCompat.Type
import net.seilent.funekit.Dpi
import net.seilent.funekit.Insets
import net.seilent.funekit.Window
import net.seilent.funekit.kit.Menu
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.screens.host.IdleClock
import net.seilent.funekit.screens.settings.SettingsModel
import net.seilent.funeplayer.Bars
import net.seilent.funeplayer.launcher.Prefs
import net.seilent.funeplayer.npInline
import net.seilent.funeplayer.ui.settings.Look
import net.seilent.funeplayer.ui.settings.SCREENS
import org.junit.Assert.assertEquals
import androidx.core.graphics.Insets as PlatformInsets

abstract class LauncherWindowRig : VolumeRig() {
    private val none = Insets(0, 0, 0, 0)
    protected val buttons = Window(720, 1280, 35, none, Insets(0, 0, 0, NAV_PX), none, none, none)
    protected val sideBar = Window(720, 1280, 35, none, Insets(0, 0, NAV_PX, 0), none, none, none)
    protected val gesture = Window(720, 1280, 35, none, Insets(0, 0, 0, HANDLE_PX), Insets(EDGE_PX, 0, EDGE_PX, 0), none, none)
    protected val built = mutableListOf<LaidScales>()
    protected val reports = mutableListOf<Bars>()
    protected val visibleTops = mutableListOf<Int>()
    protected val visibleBottoms = mutableListOf<Int>()
    protected lateinit var menu: Menu
    protected lateinit var view: View
    protected var multi by mutableStateOf(false)
    protected var dispatched = false

    protected val laid: LaidScales get() = built.last()

    protected val always: (ComponentActivity, View, Dpi) -> Window? = { _, _, _ -> buttons }

    protected val afterDispatch: (ComponentActivity, View, Dpi) -> Window? = { _, _, _ -> if (dispatched) buttons else null }

    protected fun rowOff() = Prefs.of(rule.activity).write(mapOf(Look.NAV_BAR to "off"))

    @Composable
    private fun VisibleProbe() {
        val d = LocalDensity.current
        val top = WindowInsets.systemBars.getTop(d)
        val bottom = WindowInsets.systemBars.getBottom(d)
        SideEffect {
            visibleTops += top
            visibleBottoms += bottom
        }
    }

    protected fun windowed(read: (ComponentActivity, View, Dpi) -> Window? = always, idle: IdleClock? = null) {
        npInline(rule.activity)
        val seam = LauncherSeam(read, { built += it }, { stack = it }, { menu = it })
        rule.setContent {
            view = LocalView.current
            Box {
                Launcher(null, 0, false, { null }, music = suspend { music }, gate = gate, volumeKeys = keys, idle = idle, inMultiWindow = multi, onBars = { reports += it }, seam = seam) {}
                VisibleProbe()
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        settle()
    }

    protected fun dispatch(shown: Boolean, ime: Int = 0) {
        val status = PlatformInsets.of(0, visibleTops.lastOrNull() ?: 0, 0, 0)
        val nav = PlatformInsets.of(0, 0, 0, NAV_PX)
        val insets = WindowInsetsCompat.Builder()
            .setInsetsIgnoringVisibility(Type.statusBars(), status)
            .setInsets(Type.statusBars(), status)
            .setVisible(Type.statusBars(), true)
            .setInsetsIgnoringVisibility(Type.navigationBars(), nav)
            .setInsets(Type.navigationBars(), if (shown) nav else PlatformInsets.NONE)
            .setVisible(Type.navigationBars(), shown)
            .setInsets(Type.ime(), PlatformInsets.of(0, 0, 0, ime))
            .setVisible(Type.ime(), ime > 0)
            .build()
        dispatched = true
        rule.runOnUiThread {
            ViewCompat.dispatchApplyWindowInsets(view, insets)
            Snapshot.sendApplyNotifications()
        }
        settle()
    }

    protected fun swipeUp(x: Float, y0: Float) {
        sync()
        val d = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, x, y0, d)
        frame()
        for (i in 1..SWIPE_STEPS) {
            send(MotionEvent.ACTION_MOVE, x, y0 - i * SWIPE_PX, d)
            frame()
        }
        send(MotionEvent.ACTION_UP, x, y0 - SWIPE_STEPS * SWIPE_PX, d)
        settle()
    }

    protected fun settings(): SettingsModel {
        rule.runOnUiThread {
            stack.push(Screen.Settings(stack.entry()), MoveKind.T2)
            Snapshot.sendApplyNotifications()
        }
        settle()
        until("premise: settings lands") { stack.phase == Phase.Rest && stack.top is Screen.Settings }
        val pages = models().pages
        val m = pages.entries.firstNotNullOf { pages[it] as? SettingsModel }
        rule.runOnUiThread {
            m.switchTo(m.names.indexOf(SCREENS), now())
            Snapshot.sendApplyNotifications()
        }
        settle()
        assertEquals("premise: the screens pivot is shown", SCREENS, m.names[m.pivot])
        return m
    }

    companion object {
        const val NAV_PX = 108
        const val HANDLE_PX = 63
        const val EDGE_PX = 82
        const val OPEN_FRAMES = 30
        const val SWIPE_STEPS = 10
        const val SWIPE_PX = 20f
    }
}
