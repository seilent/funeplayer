package net.seilent.funeplayer

import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import net.seilent.funeplayer.launcher.Prefs
import net.seilent.funeplayer.nowplaying.NowPlaying
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
class LockActivityDragTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @get:Rule
    val seams = LockSeamRule()

    private val app = RuntimeEnvironment.getApplication() as FuneApp
    private val kg = FakeKeyguard(locked = true, secure = true)

    @Before
    fun seams() {
        Keyguard.of = { kg }
        SafeHome.retry(app)
        rule.mainClock.autoAdvance = false
    }

    private fun awake(on: Boolean) = shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(on)

    private fun intent() = Intent(app, LockActivity::class.java)

    private fun apply() = rule.runOnUiThread { Snapshot.sendApplyNotifications() }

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

    private fun shown(): ActivityController<LockActivity> {
        Prefs.of(app).write(mapOf("clock" to "off"))
        val c = Robolectric.buildActivity(LockActivity::class.java, intent()).setup()
        step(SETTLE)
        assertNull(PlayerLink.music(app).player.state.value.track)
        assertTrue(NowPlaying.sessions.value.isEmpty())
        return c
    }

    private fun touch(a: LockActivity, action: Int, y: Float, down: Long) {
        a.window.decorView.dispatchTouchEvent(MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, X, y, 0))
        step(FRAME)
    }

    private fun drag(a: LockActivity, from: Float, to: Float): Long {
        val t = SystemClock.uptimeMillis()
        touch(a, MotionEvent.ACTION_DOWN, from, t)
        for (i in 1..MOVES) touch(a, MotionEvent.ACTION_MOVE, from + (to - from) * i / MOVES, t)
        return t
    }

    @Test
    fun pausedAsleepThenStoppedAwakeKeepsTheLockAndRestsAHeldDrag() {
        val c = shown()
        val a = c.get()
        val rest = content(a)
        val h = rest.height.toFloat()
        val t = drag(a, h * FROM, h * HELD)
        assertFalse(rest.sameAs(content(a)))
        awake(false)
        c.pause()
        awake(true)
        c.stop()
        assertFalse(a.isFinishing)
        c.restart().resume()
        step(SETTLE)
        assertTrue(rest.sameAs(content(a)))
        assertEquals(2, lockLogs().count { it == "lock: shown" })
        touch(a, MotionEvent.ACTION_CANCEL, h * HELD, t)
    }

    @Test
    fun aCommitDragOverASecureKeyguardAsksTheBouncerAndItsCancelRestsTheLock() {
        val c = shown()
        val a = c.get()
        val rest = content(a)
        val h = rest.height.toFloat()
        val t = drag(a, h * FROM, h * TO)
        touch(a, MotionEvent.ACTION_UP, h * TO, t)
        step(SETTLE)
        assertTrue("lock: opened" in lockLogs())
        assertEquals(1, kg.asks.size)
        assertFalse(rest.sameAs(content(a)))
        kg.answer(Dismissal.Cancelled)
        step(SETTLE)
        assertFalse(a.isFinishing)
        assertTrue("lock: dismiss cancelled" in lockLogs())
        assertTrue(rest.sameAs(content(a)))
    }

    @Test
    fun underIsReadAgainAtADown() {
        val a = shown().get()
        assertTrue(a.under)
        kg.locked = false
        val h = content(a).height.toFloat()
        val t = SystemClock.uptimeMillis()
        touch(a, MotionEvent.ACTION_DOWN, h * FROM, t)
        assertFalse(a.under)
        touch(a, MotionEvent.ACTION_UP, h * FROM, t)
    }

    @Test
    fun aNewIntentRestsAHeldDrag() {
        val c = shown()
        val a = c.get()
        val rest = content(a)
        val h = rest.height.toFloat()
        val t = drag(a, h * FROM, h * HELD)
        assertFalse(rest.sameAs(content(a)))
        awake(false)
        c.newIntent(intent())
        step(SETTLE)
        assertFalse(a.isFinishing)
        assertTrue(rest.sameAs(content(a)))
        touch(a, MotionEvent.ACTION_CANCEL, h * HELD, t)
    }

    private companion object {
        const val X = 180f
        const val FROM = 0.8f
        const val TO = 0.2f
        const val HELD = 0.5f
        const val MOVES = 4
        const val FRAME = 16L
        const val SETTLE = 1000L
        const val SYNCS = 4
    }
}
