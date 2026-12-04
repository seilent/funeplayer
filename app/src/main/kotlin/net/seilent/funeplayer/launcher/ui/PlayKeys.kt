package net.seilent.funeplayer.launcher.ui

import android.content.res.Configuration
import android.view.KeyEvent

class PlayKeys {
    var held: (() -> Boolean)? = null
    private var tracked = false
    private var longed = false

    fun down(e: KeyEvent, navigation: Int, npTop: Boolean): Boolean {
        if (e.keyCode != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) return false
        if (e.repeatCount > 0) return tracked
        tracked = held != null && npTop && navigation == Configuration.NAVIGATION_DPAD
        longed = false
        if (tracked) e.startTracking()
        return tracked
    }

    fun long(e: KeyEvent): Boolean {
        if (e.keyCode != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || !tracked) return false
        longed = true
        held?.invoke()
        return true
    }

    fun up(e: KeyEvent, media: (KeyEvent) -> Unit): Boolean {
        if (e.keyCode != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || !tracked) return false
        tracked = false
        if (!longed && !e.isCanceled) {
            media(KeyEvent(e.downTime, e.downTime, KeyEvent.ACTION_DOWN, e.keyCode, 0))
            media(e)
        }
        return true
    }
}
