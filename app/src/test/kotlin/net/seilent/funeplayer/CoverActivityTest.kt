package net.seilent.funeplayer

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.MotionEvent
import android.view.View
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.ViewModelProvider
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.home.HomeGeo
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funeplayer.launcher.Prefs
import net.seilent.funeplayer.launcher.ui.LauncherModels
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funeplayer.ui.settings.Look
import net.seilent.funeplayer.widget.CoverLaunch
import net.seilent.funeplayer.widget.CoverSeamRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
@Config(sdk = [35])
class CoverActivityTest {
    @get:Rule
    val seams = CoverSeamRule()

    private val app = RuntimeEnvironment.getApplication() as FuneApp
    private var now = START

    @Before
    fun seams() {
        CoverLaunch.clock = { now }
        CoverLaunch.onCover = { true }
        SafeHome.retry(app)
    }

    private fun intent(ask: Boolean) = Intent(app, CoverActivity::class.java).also { if (ask) it.action = CoverLaunch.NOW_PLAYING }

    private fun built(ask: Boolean = false): ActivityController<CoverActivity> = Robolectric.buildActivity(CoverActivity::class.java, intent(ask))

    private fun change(c: ActivityController<CoverActivity>) = c.configurationChange(Configuration(app.resources.configuration))

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun mainDisplay(): Display = app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)

    @Test
    fun theCreateIntentWithTheActionAsksOnce() {
        assertEquals(START, built(true).create().start().get().ask)
        assertEquals(0L, built(false).create().start().get().ask)
    }

    @Test
    fun aRestoreOrARecentsLaunchAsksNothing() {
        assertEquals(0L, built(true).create(Bundle()).start().get().ask)
        val recents = intent(true).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        assertEquals(0L, Robolectric.buildActivity(CoverActivity::class.java, recents).create().start().get().ask)
    }

    @Test
    fun aNewIntentWithTheActionAsksAgain() {
        val c = built(false).create().start().resume()
        now += STEP
        c.newIntent(intent(true))
        assertEquals(START + STEP, c.get().ask)
    }

    @Test
    fun anAskOutlivesAStopInsideAskMsAndNotPastIt() {
        val c = built(true).create().start().resume()
        c.pause().stop()
        now += CoverLaunch.ASK_MS
        c.start()
        assertEquals(START, c.get().ask)
        c.stop()
        now += 1
        c.start()
        assertEquals(0L, c.get().ask)
    }

    @Test
    fun theCoverLeavesTheSafeHomeRecordAndTakesNoRootBack() {
        val was = SafeHome.read(app)
        val a = built(true).create().start().resume().get()
        assertEquals(was, SafeHome.read(app))
        assertFalse(a.onBackPressedDispatcher.hasEnabledCallbacks())
        assertEquals(Resumed.Cover, app.resumed)
    }

    private fun handOff(a: CoverActivity): Intent {
        val started = shadowOf(a).nextStartedActivityForResult
        val i = started.intent
        assertEquals(MainActivity::class.java.name, i.component?.className)
        assertTrue(i.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(i.hasExtra(CoverLaunch.NO_FORWARD))
        assertEquals(Display.DEFAULT_DISPLAY, started.options.getInt(LAUNCH_DISPLAY, -1))
        assertTrue(a.isFinishing)
        assertNull(shadowOf(a).nextStartedActivityForResult)
        return i
    }

    @Test
    fun offTheCoverAResumedCoverHandsOffToMainOnceForTwoChanges() {
        val c = built().create().start().resume()
        CoverLaunch.onCover = { false }
        change(c)
        change(c)
        assertNull(handOff(c.get()).action)
    }

    @Test
    fun aStoppedCoverHandsOffOnlyAtItsNextStart() {
        val c = built().create().start().resume().pause().stop()
        CoverLaunch.onCover = { false }
        change(c)
        assertNull(shadowOf(c.get()).nextStartedActivityForResult)
        c.start()
        handOff(c.get())
    }

    @Test
    fun aCoverCreatedOffTheCoverComposesNothingAndHandsOffOnceAcrossStartAndResume() {
        CoverLaunch.onCover = { false }
        val c = built().create()
        assertEquals(Resumed.None, app.resumed)
        c.start().resume()
        assertEquals(Resumed.None, app.resumed)
        handOff(c.get())
    }

    @Test
    fun aPendingAskIsCarriedToMain() {
        val c = built(true).create().start().resume()
        CoverLaunch.onCover = { false }
        change(c)
        assertEquals(CoverLaunch.NOW_PLAYING, handOff(c.get()).action)
    }

    @Test
    fun withTheMainDisplayDarkTheHandOffWaitsForTheFocus() {
        val c = built().create().start().resume()
        shadowOf(mainDisplay()).setState(Display.STATE_OFF)
        CoverLaunch.onCover = { false }
        change(c)
        c.pause().resume()
        assertNull(shadowOf(c.get()).nextStartedActivityForResult)
        shadowOf(mainDisplay()).setState(Display.STATE_ON)
        c.get().onWindowFocusChanged(true)
        handOff(c.get())
    }

    private val none = Insets(0, 0, 0, 0)

    private fun content(a: CoverActivity): Bitmap {
        val v = a.findViewById<View>(android.R.id.content)
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        return b
    }

    private fun tap(a: CoverActivity, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        val root = a.window.decorView
        root.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        idle(TAP)
        root.dispatchTouchEvent(MotionEvent.obtain(t, t + TAP, MotionEvent.ACTION_UP, x, y, 0))
        idle(SETTLE)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w948dp-h1048dp-mdpi")
    fun theCoverHomeDrawsThreeItemsOnItsCanvasAndKeepsItsStackThroughAResize() {
        Apps.get(app).iconPx = SENTINEL
        val c = built(true).setup()
        idle(SETTLE)
        val a = c.get()
        assertEquals(START, a.ask)
        assertEquals(SENTINEL, Apps.get(app).iconPx)
        val s = scale(Window(COVER_W, COVER_H, SDK, none, none, none, none, none), Nav.None, Surface.Home)
        assertEquals(LEFT, s.left)
        assertEquals(CANVAS, s.widthPx)
        val geo = HomeGeo(s, ITEMS)
        val bmp = content(a)
        val bg = Ink.bg.toArgb()
        for (y in 0 until bmp.height step ROW_STEP) {
            for (x in listOf(0, LEFT - 1, s.left + s.widthPx, bmp.width - 1)) assertEquals("band at $x, $y", bg, bmp.getPixel(x, y))
        }
        val x0 = s.left + px(Tok.homeTextX, s.stdPpu)
        for (i in 0 until ITEMS) {
            val base = px(geo.baseline(i), s.stdPpu)
            val inked = (x0 until x0 + INK_SPAN).any { x -> (base - CAP until base).any { y -> bmp.getPixel(x, y) != bg } }
            assertTrue("item $i at baseline $base", inked)
        }
        tap(a, (x0 + INK_SPAN / 2).toFloat(), (px(geo.baseline(0), s.stdPpu) - CAP / 2).toFloat())
        val models = ViewModelProvider(a)[LauncherModels::class.java]
        assertTrue(models.pages[0] is HubModel)
        RuntimeEnvironment.setQualifiers("w720dp-h748dp")
        change(c)
        idle(SETTLE)
        assertSame(a, c.get())
        assertSame(models, ViewModelProvider(c.get())[LauncherModels::class.java])
        assertTrue(models.pages[0] is HubModel)
        a.onBackPressedDispatcher.onBackPressed()
        idle(SETTLE)
        c.recreate()
        idle(SETTLE)
        assertEquals(0L, c.get().ask)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w948dp-h1048dp-mdpi")
    fun anAskWaitingInTheCompositionStaysPendingWithNoTouch() {
        val c = built().setup()
        idle(SETTLE)
        now += STEP
        c.newIntent(intent(true))
        idle(SETTLE)
        assertEquals(START + STEP, c.get().ask)
        assertEquals(0L, ViewModelProvider(c.get())[LauncherModels::class.java].npHandled)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w948dp-h1048dp-mdpi")
    fun anAskWaitingInTheCompositionIsDroppedAtATouchDown() {
        val c = built().setup()
        idle(SETTLE)
        now += STEP
        c.newIntent(intent(true))
        idle(SETTLE)
        val a = c.get()
        val t = SystemClock.uptimeMillis()
        a.window.decorView.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, LEFT + 1f, COVER_H / 2f, 0))
        idle(TAP)
        a.window.decorView.dispatchTouchEvent(MotionEvent.obtain(t, t + TAP, MotionEvent.ACTION_CANCEL, LEFT + 1f, COVER_H / 2f, 0))
        idle(SETTLE)
        assertEquals(START + STEP, ViewModelProvider(a)[LauncherModels::class.java].npHandled)
    }

    @Test
    @Config(sdk = [27])
    @Suppress("DEPRECATION")
    fun theNavigationBarFollowsTheRowAtTheShowAndEachResume() {
        val hidden = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        val status = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        Prefs.of(app).write(mapOf(Look.NAV_BAR to "off"))
        val c = built().create()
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
        val on = built().create().start().resume()
        assertEquals("the row on hides the status bar only", status, on.get().window.decorView.systemUiVisibility and hidden)
    }

    private companion object {
        const val START = 1000L
        const val STEP = 10L
        const val LAUNCH_DISPLAY = "android.activity.launchDisplayId"
        const val TAP = 50L
        const val SETTLE = 1000L
        const val SENTINEL = 1
        const val COVER_W = 948
        const val COVER_H = 1048
        const val SDK = 35
        const val LEFT = 81
        const val CANVAS = 786
        const val ITEMS = 3
        const val ROW_STEP = 16
        const val INK_SPAN = 120
        const val CAP = 20
    }
}
