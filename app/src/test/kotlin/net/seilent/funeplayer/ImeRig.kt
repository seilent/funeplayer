package net.seilent.funeplayer

import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.view.View
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import net.seilent.funeplayer.widget.CoverSeamRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

abstract class ImeRig {
    @get:Rule
    val rule = createEmptyComposeRule()

    @get:Rule
    val seams = CoverSeamRule()

    protected val app = RuntimeEnvironment.getApplication() as FuneApp

    @Before
    fun clean() {
        SafeHome.retry(app)
        shadowOf(app).grantPermissions(app.packageName + NOT_EXPORTED)
        rule.mainClock.autoAdvance = false
    }

    private fun sync() {
        repeat(SYNCS) {
            val d = rule.mainClock.currentTime - SystemClock.uptimeMillis()
            if (d > 0) ShadowSystemClock.advanceBy(Duration.ofMillis(d))
            if (d < 0) rule.mainClock.advanceTimeBy(-d, ignoreFrameDuration = true)
        }
        assertEquals(rule.mainClock.currentTime, SystemClock.uptimeMillis())
    }

    private fun frames(ms: Long) = repeat((ms / FRAME).toInt()) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAME))
        rule.mainClock.advanceTimeBy(FRAME, ignoreFrameDuration = true)
        rule.runOnUiThread { Snapshot.sendApplyNotifications() }
        sync()
    }

    @Suppress("DEPRECATION")
    private fun ime(a: Activity, bottom: Int) {
        val content = a.findViewById<View>(android.R.id.content)
        rule.runOnUiThread {
            ViewCompat.setOnApplyWindowInsetsListener(content) { _, w -> WindowInsetsCompat.Builder(w).setSystemWindowInsets(Insets.of(0, 0, 0, bottom)).build() }
            content.requestApplyInsets()
        }
        frames(SETTLE)
    }

    @Suppress("DEPRECATION")
    protected fun riseAndFall(a: Activity, bars: WindowBars) {
        val cleared = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        frames(SETTLE)
        val decor = a.window.decorView
        assertEquals("premise: the row on hides the status bar only", View.SYSTEM_UI_FLAG_FULLSCREEN, decor.systemUiVisibility and cleared)
        decor.systemUiVisibility = decor.systemUiVisibility and cleared.inv()
        frames(SETTLE)
        ime(a, IME_PX)
        assertTrue("premise: the IME's rise reaches the window's bars", bars.ime)
        assertEquals("the IME's rise asks for no bar call", 0, decor.systemUiVisibility and cleared)
        ime(a, 0)
        assertFalse("premise: the IME's fall reaches the window's bars", bars.ime)
        assertEquals("the IME's fall hides the status bar again and keeps the navigation bar", View.SYSTEM_UI_FLAG_FULLSCREEN, decor.systemUiVisibility and cleared)
    }

    private companion object {
        const val NOT_EXPORTED = ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        const val FRAME = 16L
        const val SETTLE = 1000L
        const val SYNCS = 4
        const val IME_PX = 600
    }
}
