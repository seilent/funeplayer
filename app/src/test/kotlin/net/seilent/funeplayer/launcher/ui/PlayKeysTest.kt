package net.seilent.funeplayer.launcher.ui

import android.content.res.Configuration
import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayKeysTest {
    private fun down(repeat: Int = 0) = KeyEvent(DOWN_AT, DOWN_AT, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, repeat)

    private val up = KeyEvent(DOWN_AT, UP_AT, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0)

    @Test
    fun aHeldPlayKeyOpensTheKeysSheetWithADpadOnly() {
        val k = PlayKeys()
        var opened = 0
        k.held = {
            opened++
            true
        }
        val sent = mutableListOf<KeyEvent>()
        assertFalse("with no d-pad the key goes on", k.down(down(), Configuration.NAVIGATION_NONAV, true))
        assertFalse(k.long(down(1)))
        assertFalse(k.up(up) { sent += it })
        assertFalse("off now playing the key goes on", k.down(down(), Configuration.NAVIGATION_DPAD, false))
        assertFalse(k.down(KeyEvent(DOWN_AT, DOWN_AT, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0), Configuration.NAVIGATION_DPAD, true))
        assertTrue(k.down(down(), Configuration.NAVIGATION_DPAD, true))
        assertTrue(k.down(down(1), Configuration.NAVIGATION_DPAD, true))
        assertTrue(k.long(down(1)))
        assertEquals(1, opened)
        assertTrue(k.up(up) { sent += it })
        assertTrue("a held key sends no play key", sent.isEmpty())
        assertFalse(k.up(up) { sent += it })
    }

    @Test
    fun aShortPressOverNowPlayingGoesOnAsAMediaKey() {
        val k = PlayKeys()
        k.held = { true }
        val sent = mutableListOf<KeyEvent>()
        assertTrue(k.down(down(), Configuration.NAVIGATION_DPAD, true))
        assertTrue(k.up(up) { sent += it })
        assertEquals(listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP), sent.map { it.action })
        assertTrue(sent.all { it.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE })
    }

    private companion object {
        const val DOWN_AT = 1000L
        const val UP_AT = 1200L
    }
}
