package net.seilent.funeplayer.engine

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaybackIntentsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val service = ComponentName(context, PlaybackService::class.java)

    private fun key(i: Intent): KeyEvent = i.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)!!

    private fun media(i: Intent, code: Int) {
        assertEquals(Intent.ACTION_MEDIA_BUTTON, i.action)
        assertEquals(service, i.component)
        assertTrue(i.dataString!!, i.dataString!!.startsWith("androidx://media3.session/"))
        assertEquals(KeyEvent.ACTION_DOWN, key(i).action)
        assertEquals(code, key(i).keyCode)
    }

    private fun check(p: PendingIntent, code: Int, foreground: Boolean) {
        val s = shadowOf(p)
        media(s.savedIntent, code)
        assertEquals(code, s.requestCode)
        assertEquals(foreground, s.isForegroundService)
        assertTrue(s.isService || s.isForegroundService)
        assertTrue(p.isImmutable)
    }

    @Test
    fun previousAndNextAreMediaKeysToThePlaybackServiceSession() {
        check(PlaybackIntents.previous(context), KeyEvent.KEYCODE_MEDIA_PREVIOUS, foreground = false)
        check(PlaybackIntents.next(context), KeyEvent.KEYCODE_MEDIA_NEXT, foreground = false)
    }

    @Test
    fun playIsAnExplicitPlayKeyStartedInTheForeground() {
        check(PlaybackIntents.play(context), KeyEvent.KEYCODE_MEDIA_PLAY, foreground = true)
    }

    @Test
    fun thePauseForwardIsAnExplicitPauseKeyForStartService() {
        media(PlaybackIntents.pauseForward(context), KeyEvent.KEYCODE_MEDIA_PAUSE)
    }
}
