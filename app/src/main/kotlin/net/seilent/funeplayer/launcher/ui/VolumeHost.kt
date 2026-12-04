package net.seilent.funeplayer.launcher.ui

import android.view.KeyEvent

class VolumeKeys {
    var press: ((Int) -> Unit)? = null

    fun key(e: KeyEvent): Boolean {
        val d = when (e.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> 1
            KeyEvent.KEYCODE_VOLUME_DOWN -> -1
            else -> return false
        }
        val p = press ?: return false
        if (e.action == KeyEvent.ACTION_DOWN) p(d)
        return true
    }
}
