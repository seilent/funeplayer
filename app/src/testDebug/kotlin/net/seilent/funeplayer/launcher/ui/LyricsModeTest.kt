package net.seilent.funeplayer.launcher.ui

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.seilent.funeplayer.launcher.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class LyricsModeTest : LyricsRig() {
    private val prefs get() = Prefs.of(rule.activity)

    @Test
    fun theMarkOnATimedTrackTurnsLyricsModeOnAndStoresIt() {
        compose()
        npOn("Slow Comet")
        assertFalse("premise: lyrics mode starts off", shown())
        markTap()
        until("the mark turns lyrics mode on") { shown() }
        assertTrue(prefs.lyricsMode)
        assertEquals("lyricsMode=on\n", stored())
    }

    @Test
    @Config(application = LyricsApp::class)
    fun aStoredModeOpensNowPlayingInLyricsOnlyOnATimedTrack() {
        compose()
        npOn("Slow Comet", "Umbrella")
        until("the stored mode opens lyrics on the timed track") { shown() }
        runBlocking { fake.player.next() }
        settle()
        read("Umbrella")
        coverIn("Umbrella")
        settle()
        assertFalse("the plain track shows its cover", shown())
        assertTrue("the mode stays stored", prefs.lyricsMode)
        assertEquals("lyricsMode=on\n", stored())
    }

    @Test
    @Config(application = LyricsApp::class)
    fun theBackRingLeavesLyricsModeAndStoresOff() {
        compose()
        npOn("Slow Comet")
        until("premise: the stored mode opens lyrics") { shown() }
        backRingTap()
        until("the back ring leaves lyrics mode") { !shown() }
        assertTrue("now playing stays", stack.top?.let(::isNp) == true)
        assertFalse(prefs.lyricsMode)
        assertEquals("", stored())
    }

    @Test
    fun aLauncherWithNoPrefsGivenWritesThroughTheApplicationsOne() {
        compose()
        npOn("Slow Comet")
        runBlocking { withTimeout(WAIT_MS) { prefs.write(mapOf("later" to "7")).join() } }
        markTap()
        until("premise: the mark turns lyrics mode on") { shown() }
        assertEquals("the application's store sees the mark", "on", prefs.values.value["lyricsMode"])
        assertEquals("later=7\nlyricsMode=on\n", stored())
    }
}
