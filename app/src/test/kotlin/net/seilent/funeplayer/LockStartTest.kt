package net.seilent.funeplayer

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.media.AudioManager
import android.os.Build
import android.os.Looper
import android.os.PowerManager
import android.view.Display
import net.seilent.funeplayer.launcher.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivity
import org.robolectric.shadows.ShadowApplication
import org.robolectric.shadows.ShadowDisplayManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27, 35])
class LockStartTest {
    @get:Rule
    val seams = LockSeamRule()

    private val app = RuntimeEnvironment.getApplication() as FuneApp

    @Before
    fun clean() {
        SafeHome.retry(app)
        Prefs.of(app).write(mapOf("screenLock" to "on"))
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(false)
    }

    private fun holdHome() {
        if (Build.VERSION.SDK_INT >= 29) {
            val roles = shadowOf(app.getSystemService(RoleManager::class.java))
            roles.addAvailableRole(RoleManager.ROLE_HOME)
            roles.addHeldRole(RoleManager.ROLE_HOME)
        } else {
            val ri = ResolveInfo().apply {
                activityInfo = ActivityInfo().apply {
                    packageName = app.packageName
                    name = MainActivity::class.java.name
                }
            }
            shadowOf(app.packageManager).addResolveInfoForIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), ri)
        }
        assertTrue(HomeRole.held(app))
    }

    private fun started(): ShadowActivity.IntentForResult? = shadowOf(app).nextStartedActivityForResult

    private fun skipped(line: String) {
        LockStart.screenOff(app)
        assertNull(started())
        assertEquals(listOf(line), lockLogs())
    }

    @Test
    fun aScreenOffWithLockscreenOnAsleepAtHomePortraitInNoCallOrSafeModeStartsTheLock() {
        holdHome()
        LockStart.screenOff(app)
        val s = started()
        assertNotNull(s)
        assertEquals(ComponentName(app, LockActivity::class.java), s!!.intent.component)
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
            Intent.FLAG_ACTIVITY_NO_USER_ACTION
        assertEquals(flags, s.intent.flags and flags)
        assertEquals(Display.DEFAULT_DISPLAY, s.options.getInt(LAUNCH_DISPLAY, -1))
        assertEquals(1, lockLogs().size)
        assertTrue(lockLogs()[0], lockLogs()[0].startsWith("lock: start "))
        assertNull(started())
    }

    @Test
    fun theReceiverStartsTheLockAtAScreenOff() {
        holdHome()
        LockStart.watch(app)
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(ComponentName(app, LockActivity::class.java), started()?.intent?.component)
    }

    @Test
    @Config(sdk = [35])
    fun theAppWatchesTheScreenOffInItsMainProcess() {
        holdHome()
        val chained = Thread.getDefaultUncaughtExceptionHandler()
        try {
            ShadowApplication.setProcessName(app.packageName)
            app.onCreate()
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(ComponentName(app, LockActivity::class.java), started()?.intent?.component)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(chained)
        }
    }

    @Test
    fun lockscreenOffStartsNone() {
        holdHome()
        Prefs.of(app).write(mapOf("screenLock" to "off"))
        skipped("lock: off")
    }

    @Test
    fun aScreenOffReceivedAwakeStartsNone() {
        holdHome()
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        skipped("lock: awake at off")
    }

    @Test
    @Config(sdk = [35])
    fun notHomeStartsNoneFromApi29() {
        shadowOf(app.packageManager).removeActivity(ComponentName(app, "${app.packageName}.Home"))
        assertFalse(HomeRole.held(app))
        skipped("lock: not home")
    }

    @Test
    @Config(sdk = [27])
    fun notHomeStartsBelowApi29() {
        shadowOf(app.packageManager).removeActivity(ComponentName(app, "${app.packageName}.Home"))
        assertFalse(HomeRole.held(app))
        LockStart.screenOff(app)
        assertEquals(ComponentName(app, LockActivity::class.java), started()?.intent?.component)
    }

    @Test
    fun aCallStartsNone() {
        holdHome()
        app.getSystemService(AudioManager::class.java).mode = AudioManager.MODE_IN_CALL
        skipped("lock: in a call")
    }

    @Test
    fun aLandscapeDisplayStartsNone() {
        holdHome()
        ShadowDisplayManager.changeDisplay(Display.DEFAULT_DISPLAY, "w640dp-h360dp")
        skipped("lock: landscape")
    }

    @Test
    fun safeModeStartsNone() {
        holdHome()
        val v = SafeHome.version(app)
        SafeHome.write(app, Crashes(2, v, false, v))
        skipped("lock: safe")
    }

    private companion object {
        const val LAUNCH_DISPLAY = "android.activity.launchDisplayId"
    }
}
