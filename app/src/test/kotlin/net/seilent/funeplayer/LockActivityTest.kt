package net.seilent.funeplayer

import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.media.AudioManager
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.PowerManager
import android.view.KeyEvent
import android.view.View
import net.seilent.funeplayer.launcher.Prefs
import net.seilent.funeplayer.nowplaying.NowPlaying
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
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
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [27, 35])
class LockActivityTest {
    @get:Rule
    val seams = LockSeamRule()

    private val app = RuntimeEnvironment.getApplication() as FuneApp
    private val kg = FakeKeyguard()

    @Before
    fun seams() {
        Keyguard.of = { kg }
        SafeHome.retry(app)
    }

    private fun awake(on: Boolean) = shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(on)

    private fun intent() = Intent(app, LockActivity::class.java)

    private fun built(): ActivityController<LockActivity> = Robolectric.buildActivity(LockActivity::class.java, intent())

    private fun secure() {
        kg.locked = true
        kg.secure = true
    }

    private fun swipe() {
        kg.locked = true
        kg.secure = false
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun noAnimation(a: LockActivity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val t = shadowOf(a).getOverriddenActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE)
            assertNotNull(t)
            assertEquals(0, t!!.enterAnim)
            assertEquals(0, t.exitAnim)
        } else {
            assertEquals(0, shadowOf(a).pendingTransitionEnterAnimationResourceId)
            assertEquals(0, shadowOf(a).pendingTransitionExitAnimationResourceId)
        }
    }

    private fun clockOff() {
        Prefs.of(app).write(mapOf("clock" to "off"))
    }

    private fun noTrack() {
        assertNull(PlayerLink.music(app).player.state.value.track)
        assertTrue(NowPlaying.sessions.value.isEmpty())
    }

    private fun shown(): ActivityController<LockActivity> {
        clockOff()
        val c = built().setup()
        idle(SETTLE)
        noTrack()
        return c
    }

    private fun key(code: Int, action: Int) = KeyEvent(action, code)

    @Test
    fun aLockCreatedAwakeOverNoLockedKeyguardFinishesAsLateAndOverALockedOneStays() {
        val a = built().create().get()
        assertTrue(a.isFinishing)
        assertEquals(listOf("lock: created", "lock: late"), lockLogs())
        noAnimation(a)
        swipe()
        assertFalse(built().create().get().isFinishing)
    }

    @Test
    fun aNewIntentAwakeOverNoLockedKeyguardFinishesAsLate() {
        awake(false)
        val c = built().create().start().resume()
        awake(true)
        c.newIntent(intent())
        assertTrue(c.get().isFinishing)
        assertTrue("lock: late" in lockLogs())
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aRecreateWithSavedStateAwakeOverNoKeyguardShowsAtRest() {
        clockOff()
        awake(false)
        val first = built().setup()
        idle(SETTLE)
        noTrack()
        val rest = content(first.get())
        awake(true)
        val a = built().setup(Bundle()).get()
        idle(SETTLE)
        assertFalse(a.isFinishing)
        assertFalse("lock: late" in lockLogs())
        assertEquals(1, lockLogs().count { it == "lock: shown" })
        assertTrue(rest.sameAs(content(a)))
    }

    @Test
    fun lockShownIsLoggedAtTheFirstAwakeResumeAndNoneAtAResumeAsleep() {
        awake(false)
        val c = built().create().start().resume()
        assertEquals(Resumed.Lock, app.resumed)
        assertFalse("lock: shown" in lockLogs())
        c.pause()
        awake(true)
        c.resume()
        c.pause().resume()
        assertEquals(1, lockLogs().count { it == "lock: shown" })
    }

    @Test
    fun pausedAndStoppedAwakeFinishes() {
        secure()
        val c = built().create().start().resume().pause().stop()
        assertTrue(c.get().isFinishing)
        noAnimation(c.get())
    }

    @Test
    fun pausedAwakeThenStoppedAsleepFinishes() {
        secure()
        val c = built().create().start().resume().pause()
        awake(false)
        c.stop()
        assertTrue(c.get().isFinishing)
    }

    @Test
    fun aStopWithADismissalPendingKeepsTheLock() {
        secure()
        val c = built().create().start().resume()
        c.get().opened()
        assertEquals(1, kg.asks.size)
        assertTrue(c.get().pending)
        c.pause().stop()
        assertFalse(c.get().isFinishing)
    }

    @Test
    fun aScreenOffAndAResumeClearAStalePendingFlag() {
        secure()
        val c = built().create().start().resume()
        val a = c.get()
        a.opened()
        assertTrue(a.pending)
        c.pause().resume()
        assertFalse(a.pending)
        a.opened()
        assertTrue(a.pending)
        awake(false)
        c.pause().stop()
        assertFalse(a.pending)
        assertFalse(a.isFinishing)
        awake(true)
        c.restart().resume().pause().stop()
        assertTrue(a.isFinishing)
    }

    @Test
    fun overNoKeyguardTheOpenFinishesWithNoAnimation() {
        awake(false)
        val c = built().create().start().resume().pause()
        awake(true)
        c.resume()
        val a = c.get()
        assertTrue(kg.asks.isEmpty())
        assertFalse(a.under)
        a.opened()
        assertTrue(a.isFinishing)
        assertTrue(kg.asks.isEmpty())
        noAnimation(a)
    }

    @Test
    fun overASwipeKeyguardTheAwakeShowDismissesAndUnderHoldsUntilItLands() {
        swipe()
        awake(false)
        val c = built().create().start().resume()
        assertTrue(kg.asks.isEmpty())
        c.pause()
        awake(true)
        c.resume()
        val a = c.get()
        assertEquals(1, kg.asks.size)
        assertTrue(a.pending)
        assertTrue(a.under)
        kg.locked = false
        kg.answer(Dismissal.Done)
        assertFalse(a.under)
        assertFalse(a.pending)
        assertTrue("lock: keyguard dismissed" in lockLogs())
        assertFalse(a.isFinishing)
        a.opened()
        assertTrue(a.isFinishing)
        assertTrue(kg.asks.isEmpty())
    }

    @Test
    fun aSwipeDismissalErrorKeepsUnderAtTheShowAndFinishesAtTheOpensEnd() {
        swipe()
        val c = built().create().start().resume()
        val a = c.get()
        kg.answer(Dismissal.Failed)
        assertTrue(a.under)
        assertFalse(a.isFinishing)
        a.opened()
        assertEquals(1, kg.asks.size)
        kg.answer(Dismissal.Failed)
        assertTrue(a.isFinishing)
        assertEquals(2, lockLogs().count { it == "lock: dismiss failed" })
    }

    @Test
    fun aSwipeDismissalCancelAtTheOpensEndFinishesAndLogsItsResult() {
        swipe()
        val a = built().create().start().resume().get()
        kg.answer(Dismissal.Failed)
        a.opened()
        assertEquals(1, kg.asks.size)
        kg.answer(Dismissal.Cancelled)
        assertTrue(a.isFinishing)
        assertEquals(1, lockLogs().count { it == "lock: dismiss cancelled" })
        noAnimation(a)
    }

    @Test
    fun overASecureKeyguardOnlyTheOpenDismissesAndOnlyItsSuccessFinishes() {
        secure()
        val c = built().create().start().resume()
        val a = c.get()
        assertTrue(kg.asks.isEmpty())
        assertTrue(a.under)
        a.opened()
        assertEquals(1, kg.asks.size)
        assertFalse(a.isFinishing)
        kg.locked = false
        kg.answer(Dismissal.Done)
        assertTrue(a.isFinishing)
        noAnimation(a)
    }

    @Test
    fun aSecureDismissalErrorRestsWhileLockedAndFinishesOnceUnlocked() {
        secure()
        val a = built().create().start().resume().get()
        a.opened()
        kg.answer(Dismissal.Failed)
        assertFalse(a.isFinishing)
        assertTrue(a.under)
        assertTrue("lock: dismiss failed" in lockLogs())
        a.opened()
        kg.locked = false
        kg.answer(Dismissal.Failed)
        assertTrue(a.isFinishing)
    }

    @Test
    @Config(sdk = [27])
    @Suppress("DEPRECATION")
    fun theStatusAndNavigationBarsAreHiddenAtTheShowAndAtEachResume() {
        secure()
        val c = shown()
        val decor = c.get().window.decorView
        val hidden = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        assertEquals(hidden, decor.systemUiVisibility and hidden)
        decor.systemUiVisibility = 0
        c.pause().resume()
        assertEquals(hidden, decor.systemUiVisibility and hidden)
    }

    @Test
    fun backIsEaten() {
        secure()
        val a = built().create().start().resume().get()
        assertTrue(a.onBackPressedDispatcher.hasEnabledCallbacks())
        a.onBackPressedDispatcher.onBackPressed()
        assertFalse(a.isFinishing)
    }

    @Test
    fun aVolumeKeyBeforeTheFirstCompositionGoesToTheSystemAndAfterItIsTheLocks() {
        secure()
        clockOff()
        val c = built().create()
        val a = c.get()
        assertFalse(a.onKeyDown(KeyEvent.KEYCODE_VOLUME_UP, key(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_DOWN)))
        assertFalse(a.onKeyUp(KeyEvent.KEYCODE_VOLUME_UP, key(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_UP)))
        assertEquals(1, lockLogs().count { it == "lock: key early" })
        c.start().resume().visible()
        idle(SETTLE)
        assertTrue(a.onKeyDown(KeyEvent.KEYCODE_VOLUME_UP, key(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_DOWN)))
        assertTrue(a.onKeyUp(KeyEvent.KEYCODE_VOLUME_UP, key(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_UP)))
        idle(SETTLE)
        assertEquals(1, lockLogs().count { it == "lock: key early" })
    }

    @Test
    fun aVolumeKeyInACallAndAMediaKeyGoToTheSystem() {
        secure()
        val a = shown().get()
        val audio = app.getSystemService(AudioManager::class.java)
        audio.mode = AudioManager.MODE_IN_CALL
        assertFalse(a.onKeyDown(KeyEvent.KEYCODE_VOLUME_DOWN, key(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN)))
        assertFalse(a.onKeyUp(KeyEvent.KEYCODE_VOLUME_DOWN, key(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP)))
        audio.mode = AudioManager.MODE_NORMAL
        assertFalse(a.onKeyDown(KeyEvent.KEYCODE_MEDIA_NEXT, key(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN)))
        assertTrue(a.onKeyDown(KeyEvent.KEYCODE_VOLUME_DOWN, key(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN)))
        assertTrue(a.onKeyUp(KeyEvent.KEYCODE_VOLUME_DOWN, key(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP)))
        idle(SETTLE)
    }

    @Test
    fun clockOffInThePrefsDrawsNoClock() {
        secure()
        val a = built().create().get()
        clockOff()
        assertEquals("", a.clock())
        Prefs.of(app).write(mapOf("clock" to "24h"))
        assertNotEquals("", a.clock())
    }

    @Test
    fun theStartStartsNowPlaying() {
        NowPlaying.stop()
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationListenerAccessGranted(NowPlaying.component(app), true)
        val session = MediaSession(app, "lock")
        shadowOf(app.getSystemService(MediaSessionManager::class.java)).addController(session.controller)
        try {
            secure()
            built().create().start()
            assertEquals(1, NowPlaying.sessions.value.size)
        } finally {
            NowPlaying.stop()
            session.release()
        }
    }

    private companion object {
        const val SETTLE = 1000L
    }
}
