package net.seilent.funeplayer.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.view.KeyEvent
import net.seilent.funeplayer.CoverActivity
import net.seilent.funeplayer.engine.PlaybackService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CoverWidgetTest {
    private val ctx = RuntimeEnvironment.getApplication()

    @After
    fun reset() = CoverPush.reset()

    private fun state(playing: Boolean, track: Long? = 7) = CoverState(track, "t", "a", playing, null)

    @Test
    fun thePauseActionIsABroadcastToTheWidgetWithThePauseKeyCode() {
        val s = shadowOf(CoverWidget.pause(ctx))
        assertTrue(s.isBroadcast)
        assertEquals(KeyEvent.KEYCODE_MEDIA_PAUSE, s.requestCode)
        assertEquals(CoverWidget.PAUSE, s.savedIntent.action)
        assertEquals(ComponentName(ctx, CoverWidget::class.java), s.savedIntent.component)
    }

    @Test
    fun thePlayRingPlaysWhilePausedPausesWhilePlayingAndIsInertWithNothingQueued() {
        val paused = shadowOf(CoverClicks.of(ctx, state(false)).play!!)
        assertTrue(paused.isForegroundService)
        assertEquals(KeyEvent.KEYCODE_MEDIA_PLAY, paused.requestCode)
        val playing = shadowOf(CoverClicks.of(ctx, state(true)).play!!)
        assertTrue(playing.isBroadcast)
        assertEquals(CoverWidget.PAUSE, playing.savedIntent.action)
        assertNull(CoverClicks.of(ctx, state(true, track = null)).play)
        assertNull(CoverClicks.of(ctx, CoverState.NONE).play)
        val c = CoverClicks.of(ctx, state(false))
        assertEquals(KeyEvent.KEYCODE_MEDIA_PREVIOUS, shadowOf(c.previous).requestCode)
        assertEquals(KeyEvent.KEYCODE_MEDIA_NEXT, shadowOf(c.next).requestCode)
    }

    @Test
    fun theArtOpensNowPlayingOnTheCoverThroughOneImmutablePendingIntentWithNoOptions() {
        val pi = CoverClicks.of(ctx, state(true)).art
        val s = shadowOf(pi)
        assertTrue(s.isActivityIntent)
        assertEquals(CoverActivity::class.java.name, s.savedIntent.component?.className)
        assertEquals(CoverLaunch.NOW_PLAYING, s.savedIntent.action)
        assertTrue(s.isImmutable)
        assertNull(s.options)
        assertEquals(pi, CoverClicks.of(ctx, state(false, null)).art)
        assertEquals(pi, CoverLaunch.pending(ctx))
    }

    @Test
    fun thePauseActionRedrawsWithNoEngineForwardsToARunningSessionAndElsePosts() {
        var forwarded = 0
        assertEquals(PauseWay.Redraw, CoverWidget.pauseWay(false, true) { forwarded++; true })
        assertEquals(0, forwarded)
        assertEquals(PauseWay.Forward, CoverWidget.pauseWay(true, true) { forwarded++; true })
        assertEquals(1, forwarded)
        assertEquals(PauseWay.Post, CoverWidget.pauseWay(true, true) { forwarded++; false })
        assertEquals(2, forwarded)
        assertEquals(PauseWay.Post, CoverWidget.pauseWay(true, false) { forwarded++; true })
        assertEquals(2, forwarded)
    }

    @Test
    fun anUpdateWithNoEngineBuildsNoEngine() {
        CoverWidget().onReceive(ctx, Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(1)))
        CoverWidget().onReceive(ctx, Intent(CoverWidget.PAUSE))
        val flushed = CountDownLatch(1)
        CoverPush.request(ctx, intArrayOf(1), true) { flushed.countDown() }
        assertTrue(flushed.await(5, TimeUnit.SECONDS))
        assertFalse(File(ctx.filesDir, "player-starts").exists())
    }

    @Test
    fun thePauseForwardStartsThePlaybackServiceWithThePauseKey() {
        assertTrue(CoverWidget.forward(ctx))
        val i = shadowOf(ctx).nextStartedService
        assertEquals(ComponentName(ctx, PlaybackService::class.java), i.component)
        assertEquals(Intent.ACTION_MEDIA_BUTTON, i.action)
        assertEquals(KeyEvent.KEYCODE_MEDIA_PAUSE, i.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)!!.keyCode)
    }
}
