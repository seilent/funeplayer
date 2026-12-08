package net.seilent.funeplayer

import android.content.Context
import net.seilent.funeplayer.launcher.Prefs
import net.seilent.funeplayer.ui.settings.Look

data class Bars(val row: Boolean, val scene: Boolean, val ime: Boolean = false)

class WindowBars {
    private var row = true
    var scene = false
        private set
    var ime = false
        private set

    val shown: Boolean get() = row && !scene

    fun take(b: Bars): Boolean {
        val moved = b.row != row || b.scene != scene
        row = b.row
        scene = b.scene
        ime = b.ime
        return moved || !b.ime
    }

    fun created(c: Context) {
        take(Bars(Look.of(Prefs.of(c).values.value).navBar, false))
    }

    fun landed() {
        scene = false
    }
}
