package net.seilent.funeplayer

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.View
import androidx.core.os.bundleOf
import net.seilent.funeplayer.launcher.Prefs
import net.seilent.funeplayer.ui.settings.Look
import net.seilent.funeplayer.widget.CoverLaunch
import net.seilent.funeplayer.widget.CoverSeamRule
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
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27, 29, 35])
class MainActivityTest {
    @get:Rule
    val seams = CoverSeamRule()

    private val app = RuntimeEnvironment.getApplication() as FuneApp
    private val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    private val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

    @Before
    fun clean() {
        SafeHome.retry(app)
        shadowOf(app).grantPermissions(app.packageName + NOT_EXPORTED)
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

    @Test
    fun theLauncherActivityIsLockedToPortrait() {
        val app = RuntimeEnvironment.getApplication()
        val info = app.packageManager.getActivityInfo(ComponentName(app, MainActivity::class.java), 0)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, info.screenOrientation)
    }

    @Test
    fun rootBackDoesNothingWhileHoldingHomeAsTheHomeTask() {
        holdHome()
        val a = Robolectric.buildActivity(MainActivity::class.java, home).create().start().get()
        a.onBackPressedDispatcher.onBackPressed()
        assertFalse(shadowOf(a).isTaskMovedToBack)
        assertFalse(a.isFinishing)
    }

    private fun backLeavesHome(a: MainActivity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            assertFalse(a.onBackPressedDispatcher.hasEnabledCallbacks())
            return
        }
        a.onBackPressedDispatcher.onBackPressed()
        assertTrue(shadowOf(a).isTaskMovedToBack)
        assertFalse(a.isFinishing)
    }

    @Test
    fun rootBackLeavesWhenNotTheHomeTask() {
        holdHome()
        backLeavesHome(Robolectric.buildActivity(MainActivity::class.java, launcher).create().start().get())
    }

    @Test
    fun aHomeIntentToTheRunningActivityMakesItTheHomeTask() {
        holdHome()
        val c = Robolectric.buildActivity(MainActivity::class.java, launcher).create().start()
        c.newIntent(home)
        val a = c.get()
        assertTrue(a.onBackPressedDispatcher.hasEnabledCallbacks())
        a.onBackPressedDispatcher.onBackPressed()
        assertFalse(shadowOf(a).isTaskMovedToBack)
    }

    @Test
    fun aCrashInsideSafeHomeOpensTheHomeSettingsAtTheNextStart() {
        val v = SafeHome.version(app)
        SafeHome.write(app, Crashes(2, v, true, v))
        val a = Robolectric.buildActivity(MainActivity::class.java, launcher).create().get()
        assertEquals(Settings.ACTION_HOME_SETTINGS, shadowOf(a).nextStartedActivity?.action)
    }

    @Test
    @Config(sdk = [29, 35])
    fun rootBackMovesTheHomeTaskBackWhenFuneplayerDoesNotHoldHome() {
        assertFalse(HomeRole.held(app))
        val a = Robolectric.buildActivity(MainActivity::class.java, home).create().start().get()
        assertTrue(a.onBackPressedDispatcher.hasEnabledCallbacks())
        a.onBackPressedDispatcher.onBackPressed()
        assertTrue(shadowOf(a).isTaskMovedToBack)
        assertFalse(a.isFinishing)
    }

    private fun saved(): Bundle {
        val c = Robolectric.buildActivity(MainActivity::class.java, launcher).create().start()
        c.get().savedStateRegistry.registerSavedStateProvider(PROBE) { bundleOf(PROBE to true) }
        return Bundle().also { c.saveInstanceState(it) }
    }

    private fun restored(intent: Intent, out: Bundle): Boolean {
        val a = Robolectric.buildActivity(MainActivity::class.java, intent).create(out).get()
        return a.savedStateRegistry.consumeRestoredStateForKey(PROBE) != null
    }

    @Test
    fun aColdStartFromHomeLandsOnHomeAndDropsTheSavedState() {
        val out = saved()
        app.launched = false
        assertFalse(restored(home, out))
    }

    @Test
    fun aWarmRecreateFromHomeKeepsTheSavedState() {
        val out = saved()
        assertTrue(app.launched)
        assertTrue(restored(home, out))
    }

    @Test
    fun aColdStartFromTheAppListKeepsTheSavedState() {
        val out = saved()
        app.launched = false
        assertTrue(restored(launcher, out))
    }

    @Test
    fun safeHomeStartsWithNoRestoredState() {
        val out = saved()
        SafeHome.write(app, Crashes(2, SafeHome.version(app), false, SafeHome.version(app)))
        assertFalse(restored(launcher, out))
    }

    private var now = ASKED_AT

    private fun onCover(on: Boolean) {
        CoverLaunch.onCover = { on }
        CoverLaunch.displayId = { if (on) COVER_ID else Display.DEFAULT_DISPLAY }
        CoverLaunch.clock = { now }
    }

    private fun change(c: ActivityController<MainActivity>, on: Boolean) {
        onCover(on)
        c.configurationChange(Configuration(app.resources.configuration))
    }

    private fun forwarded(a: MainActivity): Intent {
        val started = shadowOf(a).nextStartedActivityForResult
        assertEquals(CoverActivity::class.java.name, started.intent.component?.className)
        assertEquals(COVER_ID, started.options.getInt(LAUNCH_DISPLAY, -1))
        assertNull(shadowOf(a).nextStartedActivityForResult)
        return started.intent
    }

    private fun none(a: MainActivity) = assertNull(shadowOf(a).nextStartedActivityForResult)

    private fun noForward(ask: Boolean = false) = CoverLaunch.main(app, ask)

    private fun mainDisplay(): Display = app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)

    @Test
    @Config(sdk = [35])
    fun aCreateOnACoverForwardsToTheCoverBeforeAnyRecord() {
        val was = SafeHome.read(app)
        onCover(true)
        val a = Robolectric.buildActivity(MainActivity::class.java, launcher).create().get()
        assertNull(forwarded(a).action)
        assertTrue(a.isFinishing)
        assertFalse(app.launched)
        assertEquals(was, SafeHome.read(app))
    }

    @Test
    @Config(sdk = [35])
    fun aChangeIntoACoverForwardsAndFinishesALauncherTaskAndMovesTheHomeTaskBack() {
        onCover(false)
        val c = Robolectric.buildActivity(MainActivity::class.java, launcher).create().start().resume()
        change(c, true)
        forwarded(c.get())
        assertTrue(c.get().isFinishing)
        onCover(false)
        val h = Robolectric.buildActivity(MainActivity::class.java, home).create().start().resume()
        change(h, true)
        forwarded(h.get())
        assertTrue(shadowOf(h.get()).isTaskMovedToBack)
        assertFalse(h.get().isFinishing)
    }

    @Test
    @Config(sdk = [35])
    fun aChangeOnTheCoverItWasCreatedOnForwardsNothing() {
        onCover(true)
        val c = Robolectric.buildActivity(MainActivity::class.java, noForward()).create().start().resume()
        none(c.get())
        assertEquals(Resumed.Main, app.resumed)
        change(c, true)
        none(c.get())
        assertFalse(c.get().isFinishing)
    }

    @Test
    @Config(sdk = [35])
    fun aTaskBornFromAHandOffStillForwardsWhenItMovesOntoTheCover() {
        onCover(false)
        val c = Robolectric.buildActivity(MainActivity::class.java, noForward()).create().start().resume()
        change(c, true)
        forwarded(c.get())
    }

    @Test
    @Config(sdk = [35])
    fun aNewIntentCarryingNoForwardNeverForwards() {
        onCover(true)
        val c = Robolectric.buildActivity(MainActivity::class.java, noForward()).create().start().resume()
        c.newIntent(noForward())
        none(c.get())
    }

    @Test
    @Config(sdk = [35])
    fun aDarkCoverForwardsNothingUntilAFocusAfterItLights() {
        onCover(false)
        val c = Robolectric.buildActivity(MainActivity::class.java, launcher).create().start().resume()
        shadowOf(mainDisplay()).setState(Display.STATE_OFF)
        change(c, true)
        c.pause().resume()
        none(c.get())
        shadowOf(mainDisplay()).setState(Display.STATE_ON)
        c.get().onWindowFocusChanged(true)
        forwarded(c.get())
    }

    @Test
    @Config(sdk = [35])
    fun theHomeTaskForwardsAtEachClose() {
        onCover(false)
        val c = Robolectric.buildActivity(MainActivity::class.java, home).create().start().resume()
        change(c, true)
        forwarded(c.get())
        change(c, false)
        none(c.get())
        change(c, true)
        forwarded(c.get())
    }

    @Test
    @Config(sdk = [35])
    fun aCloseWhileAHandedOffAskIsPendingCarriesIt() {
        onCover(false)
        val c = Robolectric.buildActivity(MainActivity::class.java, noForward(ask = true)).create().start().resume()
        change(c, true)
        assertEquals(CoverLaunch.NOW_PLAYING, forwarded(c.get()).action)
    }

    @Test
    @Config(sdk = [35])
    fun aNewIntentOnTheCoverAfterAForwardForwardsAgain() {
        onCover(false)
        val c = Robolectric.buildActivity(MainActivity::class.java, home).create().start().resume()
        change(c, true)
        forwarded(c.get())
        c.newIntent(launcher)
        forwarded(c.get())
    }

    @Test
    @Config(sdk = [35])
    fun anAskOlderThanAskMsIsNotCarried() {
        onCover(false)
        val c = Robolectric.buildActivity(MainActivity::class.java, noForward(ask = true)).create().start().resume()
        c.pause().stop()
        now += CoverLaunch.ASK_MS + 1
        c.start().resume()
        change(c, true)
        assertNull(forwarded(c.get()).action)
    }

    private fun live(c: ActivityController<MainActivity>): MainActivity {
        val a = c.get()
        a.onWindowFocusChanged(true)
        assertFalse("premise: a resumed focused lit window is here", a.idle.away)
        ShadowSystemClock.advanceBy(Duration.ofMillis(IDLE_MS))
        return a
    }

    private fun screen(action: String) {
        val i = Intent(action).setPackage(app.packageName)
        if (Build.VERSION.SDK_INT >= 33) app.sendBroadcast(i) else app.sendBroadcast(i, app.packageName + NOT_EXPORTED)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun aWindowFocusLossMarksTheClockAway() {
        val a = live(Robolectric.buildActivity(MainActivity::class.java, launcher).create().start().resume())
        a.onWindowFocusChanged(false)
        assertTrue(a.idle.away)
        a.onWindowFocusChanged(true)
        assertFalse(a.idle.away)
        assertEquals("the focus back stamps", SystemClock.uptimeMillis(), a.idle.last)
    }

    @Test
    fun aPauseMarksTheClockAwayAndAResumeStampsIt() {
        val c = Robolectric.buildActivity(MainActivity::class.java, launcher).create().start().resume()
        val a = live(c)
        c.pause()
        assertTrue("the pause is away", a.idle.away)
        ShadowSystemClock.advanceBy(Duration.ofMillis(IDLE_MS))
        c.resume()
        assertFalse(a.idle.away)
        assertEquals("the resume stamps", SystemClock.uptimeMillis(), a.idle.last)
    }

    @Test
    fun aHomeIntentStampsTheClock() {
        val c = Robolectric.buildActivity(MainActivity::class.java, launcher).create().start()
        val a = c.get()
        val was = a.idle.last
        ShadowSystemClock.advanceBy(Duration.ofMillis(IDLE_MS))
        c.newIntent(home)
        assertTrue("premise: the clock moved", SystemClock.uptimeMillis() > was)
        assertEquals("the intent stamps", SystemClock.uptimeMillis(), a.idle.last)
    }

    @Test
    fun aBackAtTheRootStampsTheClock() {
        val a = live(Robolectric.buildActivity(MainActivity::class.java, home).create().start().resume())
        assertTrue("premise: the root callback takes the back", a.onBackPressedDispatcher.hasEnabledCallbacks())
        a.onBackPressedDispatcher.onBackPressed()
        assertEquals("the root back stamps", SystemClock.uptimeMillis(), a.idle.last)
    }

    @Test
    fun aNewLauncherIsAwayUntilItsOwnFocusGain() {
        val first = Robolectric.buildActivity(MainActivity::class.java, launcher).create().start().resume()
        live(first)
        first.pause().stop().destroy()
        val c = Robolectric.buildActivity(MainActivity::class.java, launcher).create().start().resume()
        val a = c.get()
        assertTrue("the new window has no focus yet", a.idle.away)
        a.onWindowFocusChanged(true)
        assertFalse(a.idle.away)
    }

    @Test
    fun aScreenOffBroadcastMarksTheClockAwayAndItsOnStampsIt() {
        val a = live(Robolectric.buildActivity(MainActivity::class.java, launcher).create().start().resume())
        screen(Intent.ACTION_SCREEN_OFF)
        assertTrue("the screen off is away", a.idle.away)
        ShadowSystemClock.advanceBy(Duration.ofMillis(IDLE_MS))
        screen(Intent.ACTION_SCREEN_ON)
        assertFalse(a.idle.away)
        assertEquals("the wake stamps", SystemClock.uptimeMillis(), a.idle.last)
    }

    @Test
    @Config(sdk = [27, 29])
    @Suppress("DEPRECATION")
    fun theNavigationBarFollowsTheRowAtTheShowAndEachResume() {
        val hidden = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        val status = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        Prefs.of(app).write(mapOf(Look.NAV_BAR to "off"))
        val c = Robolectric.buildActivity(MainActivity::class.java, launcher).create()
        val decor = c.get().window.decorView
        assertEquals("the create hides both bars", hidden, decor.systemUiVisibility and hidden)
        c.start().resume()
        decor.systemUiVisibility = 0
        c.pause().resume()
        assertEquals("the resume hides both bars again", hidden, decor.systemUiVisibility and hidden)
        decor.systemUiVisibility = 0
        c.get().onWindowFocusChanged(true)
        assertEquals("a focus gain hides both bars again", hidden, decor.systemUiVisibility and hidden)
        c.pause().stop().destroy()
        Prefs.of(app).write(mapOf(Look.NAV_BAR to "on"))
        val on = Robolectric.buildActivity(MainActivity::class.java, launcher).create().start().resume()
        assertEquals("the row on hides the status bar only", status, on.get().window.decorView.systemUiVisibility and hidden)
    }

    @Test
    @Config(sdk = [27])
    @Suppress("DEPRECATION")
    fun aPauseDuringTheSaverShowsTheBarAgainAtTheResume() {
        val hidden = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        val status = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        val c = Robolectric.buildActivity(MainActivity::class.java, launcher).create().start().resume()
        val a = c.get()
        a.bars.take(Bars(row = true, scene = true))
        assertFalse("premise: the saver's scene hides the bar", a.bars.shown)
        c.pause()
        val decor = a.window.decorView
        decor.systemUiVisibility = 0
        c.resume()
        assertEquals("the resume after the pause's land shows the bar the row asks for", status, decor.systemUiVisibility and hidden)
    }

    companion object {
        private const val PROBE = "probe"
        private const val IDLE_MS = 5_000L
        private const val NOT_EXPORTED = ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        private const val COVER_ID = 1
        private const val ASKED_AT = 1000L
        private const val LAUNCH_DISPLAY = "android.activity.launchDisplayId"
    }
}
