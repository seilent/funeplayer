package net.seilent.funeplayer.launcher.ui

import kotlinx.coroutines.runBlocking
import net.seilent.funekit.api.Listing
import net.seilent.funekit.fake.FakeSet
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funeplayer.launcher.Prefs
import net.seilent.funeplayer.ui.settings.Look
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
class NpBandTest : LauncherWindowRig() {
    override val set: FakeSet get() = FakeSet.Main

    private fun looks(navBar: Boolean, gestures: Boolean) =
        Prefs.of(rule.activity).write(mapOf(Look.NAV_BAR to if (navBar) "on" else "off", Look.GESTURES to if (gestures) "on" else "off"))

    private fun npAt(title: String? = null) {
        if (title == null) {
            playing()
        } else {
            val id = runBlocking { fake.library.view().page(Listing.Songs, 0, SONGS).rows.first { it.title == title }.id }
            runBlocking { fake.player.play(listOf(id), 0, 0) }
            settle()
        }
        toNp()
    }

    private fun bandSwipe() {
        val band = px(Tok.gesture_bottom, laid.page.touchPpu)
        swipeUp(laid.page.widthPx / 2f, laid.page.heightPx - band / 2f)
        settle()
    }

    private fun top(): MusicPage? = (stack.top as? Screen.Music)?.page

    private fun released(): Boolean = !models().music.np.bottomBand

    @Test
    fun aSwipeUpFromTheBandOnNowPlayingOpensTheQueueWithGesturesOn() {
        looks(navBar = true, gestures = true)
        windowed()
        npAt()
        bandSwipe()
        until("a swipe up from the band opens the queue (funeOS player/ui/app.cpp App::swipe_watch :40513-40519, App::swipe_act :40723-40727, v0.4.5)") {
            stack.phase == Phase.Rest && top() == MusicPage.Queue
        }
        assertFalse("GESTURES on reserves the band", released())
    }

    @Test
    fun aSwipeUpFromTheBandWithLyricsShownOpensNothing() {
        looks(navBar = true, gestures = true)
        Prefs.of(rule.activity).setLyricsMode(true)
        windowed()
        npAt(TIMED)
        until("premise: the lyrics show") { models().music.np.lyricsShown() }
        bandSwipe()
        assertEquals("no queue opens over the lyrics (funeOS player/ui/app.cpp App::swipe_act :40726, v0.4.5)", MusicPage.NowPlaying, top())
    }

    @Test
    fun theBandReservedForTheHiddenBarKeepsNowPlaying() {
        looks(navBar = false, gestures = false)
        windowed()
        npAt()
        bandSwipe()
        assertEquals("the swipe only reveals Android's bar", MusicPage.NowPlaying, top())
        assertFalse("the hidden bar reserves the band (funeOS player/ui/app.cpp App::vol_touch :18717, v0.4.5)", released())
    }

    @Test
    fun aSwipeUpFromTheBandWhileTheHiddenBarArmsItsRevealOpensNothing() {
        looks(navBar = false, gestures = true)
        windowed()
        npAt()
        bandSwipe()
        assertEquals("the reveal arm wins over GESTURES (funeOS player/ui/app.cpp App::swipe_watch :40516-40517, App::swipe_act :40724-40725, v0.4.5)", MusicPage.NowPlaying, top())
    }

    @Test
    fun withGesturesOffAndTheBarShownNowPlayingReleasesTheBand() {
        looks(navBar = true, gestures = false)
        windowed()
        npAt()
        bandSwipe()
        assertEquals("a band swipe with GESTURES off opens nothing", MusicPage.NowPlaying, top())
        assertTrue("the band is released for now playing's rings, slide and volume plate (funeOS player/ui/app.cpp App::vol_touch :18717, v0.4.5)", released())
    }

    private companion object {
        const val SONGS = 200
        const val TIMED = "Slow Comet"
    }
}
