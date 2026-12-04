package net.seilent.funeplayer

import android.app.Application
import android.os.Looper
import net.seilent.funeplayer.widget.CoverSeamRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowApplication
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SafeHomeTest {
    @get:Rule
    val seams = CoverSeamRule()

    private val app: Application = RuntimeEnvironment.getApplication()

    @Test
    fun twoCrashesEachInsideTheirFirstMinuteStartSafeHome() {
        val one = Crashes().crashed(5_000, 7)
        assertEquals(Crashes(1, Crashes.NONE, false, 7), one)
        assertEquals(Crashes(2, 7, false, 7), one.crashed(59_999, 7))
    }

    @Test
    fun aCrashAfterTheFirstMinuteIsNotCounted() {
        assertEquals(Crashes(0, Crashes.NONE, false, 7), Crashes().crashed(5_000, 7).crashed(60_000, 7))
    }

    @Test
    fun aStartThatSurvivesTheMinuteResetsTheCounter() {
        val c = Crashes().crashed(5_000, 7).survived()
        assertEquals(0, c.count)
        assertEquals(Crashes(1, Crashes.NONE, false, 7), c.crashed(5_000, 7))
    }

    @Test
    fun aCrashInsideSafeHomeAsksForTheHomeSettings() {
        assertEquals(Crashes(2, 7, true, 7), Crashes(2, 7, false, 7).crashed(5_000, 7))
    }

    @Test
    fun aNewVersionCodeEndsSafeHomeAndTheCount() {
        assertEquals(Crashes(version = 8), Crashes(2, 7, true, 7).started(8))
        assertEquals(Crashes(2, 7, true, 7), Crashes(2, 7, true, 7).started(7))
        assertEquals(Crashes(version = 8), Crashes(1, Crashes.NONE, false, 7).started(8))
        assertEquals(Crashes(1, Crashes.NONE, false, 8), Crashes(1, Crashes.NONE, false, 7).crashed(5_000, 8))
    }

    @Test
    fun theRecordReadsBackAndRejectsGarbage() {
        val c = Crashes(2, 7, true, 7)
        assertEquals(c, Crashes.decode(c.encode()))
        assertEquals(Crashes(), Crashes.decode("2 x true 7"))
        assertEquals(Crashes(), Crashes.decode("2 7 true"))
        assertEquals(Crashes(), Crashes.decode(null))
    }

    @Test
    fun onlyTheMainProcessCounts() {
        assertEquals("net.seilent.funeplayer", SafeHome.processName("net.seilent.funeplayer\u0000\u0000"))
        assertTrue(SafeHome.main("net.seilent.funeplayer", "net.seilent.funeplayer"))
        assertFalse(SafeHome.main("net.seilent.funeplayer", "net.seilent.funeplayer:player"))
        assertFalse(SafeHome.main("net.seilent.funeplayer", null))
    }

    private fun installed(block: () -> Unit) {
        val was = Thread.getDefaultUncaughtExceptionHandler()
        try {
            block()
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(was)
        }
    }

    @Test
    fun theHandlerWritesTheCrashBeforeChaining() = installed {
        SafeHome.retry(app)
        var chained = 0
        var seen: Crashes? = null
        Thread.setDefaultUncaughtExceptionHandler { _, _ ->
            seen = SafeHome.read(app)
            chained++
        }
        ShadowApplication.setProcessName(app.packageName)
        SafeHome.install(app)
        Thread.getDefaultUncaughtExceptionHandler()?.uncaughtException(Thread.currentThread(), IllegalStateException())
        assertEquals(1, chained)
        assertEquals(1, seen?.count)
    }

    @Test
    fun aStartThatLivesSixtySecondsResetsTheCount() = installed {
        val v = SafeHome.version(app)
        SafeHome.write(app, Crashes(1, Crashes.NONE, false, v))
        ShadowApplication.setProcessName(app.packageName)
        SafeHome.install(app)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(Crashes.WINDOW_MS - 1))
        assertEquals(1, SafeHome.read(app).count)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertEquals(0, SafeHome.read(app).count)
    }

    @Test
    fun aStartInSafeHomeOpensTheSettingsOnceAndKeepsSafeHome() {
        val v = SafeHome.version(app)
        SafeHome.write(app, Crashes(2, v, true, v))
        val first = SafeHome.start(app)
        assertTrue(first.safe)
        assertTrue(first.settings)
        val second = SafeHome.start(app)
        assertTrue(second.safe)
        assertFalse(second.settings)
        SafeHome.retry(app)
        assertFalse(SafeHome.start(app).safe)
    }

    private fun crashWith(resumed: Resumed, launched: Boolean): Crashes? {
        var seen: Crashes? = null
        installed {
            SafeHome.retry(app)
            val f = app as FuneApp
            f.launched = launched
            f.resumed = resumed
            Thread.setDefaultUncaughtExceptionHandler { _, _ -> seen = SafeHome.read(app) }
            ShadowApplication.setProcessName(app.packageName)
            SafeHome.install(app)
            Thread.getDefaultUncaughtExceptionHandler()?.uncaughtException(Thread.currentThread(), IllegalStateException())
        }
        return seen
    }

    @Test
    fun aCrashWhileTheCoverIsResumedLeavesTheRecordWhoeverStartedTheProcess() {
        assertEquals(0, crashWith(Resumed.Cover, true)?.count)
        assertEquals(0, crashWith(Resumed.Cover, false)?.count)
    }

    @Test
    fun aCrashWhileHomeIsResumedCountsWhoeverStartedTheProcess() {
        assertEquals(1, crashWith(Resumed.Main, true)?.count)
        assertEquals(1, crashWith(Resumed.Main, false)?.count)
    }

    @Test
    fun aCrashWhileTheLockIsResumedCountsWhoeverStartedTheProcess() {
        assertEquals(1, crashWith(Resumed.Lock, true)?.count)
        assertEquals(1, crashWith(Resumed.Lock, false)?.count)
    }

    @Test
    fun aHomeCreateAfterACoverResumeCountsItsCrash() {
        (app as FuneApp).resumed = Resumed.Cover
        Robolectric.buildActivity(MainActivity::class.java).create()
        assertEquals(Resumed.Main, (app as FuneApp).resumed)
        assertEquals(1, crashWith((app as FuneApp).resumed, true)?.count)
    }
}
