package net.seilent.funeplayer.launcher.ui

import android.view.KeyEvent

class SaverKeys {
    var onKey: ((KeyEvent) -> Boolean)? = null
    var onLand: (() -> Unit)? = null

    fun key(e: KeyEvent): Boolean = onKey?.invoke(e) == true

    fun land() {
        onLand?.invoke()
    }
}
