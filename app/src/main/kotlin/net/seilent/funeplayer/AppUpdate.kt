package net.seilent.funeplayer

import android.content.Intent
import kotlinx.coroutines.flow.StateFlow
import net.seilent.funeplayer.ui.settings.UpdateView

interface AppUpdate {
    val view: StateFlow<UpdateView>
    var front: ((Intent) -> Boolean)?
    var askNotify: (() -> Boolean)?

    fun check()

    fun due()

    fun install()

    fun cancel()

    fun resumed(canInstall: Boolean)

    fun notifyAnswered(granted: Boolean)

    fun shown(toast: (String, String) -> Unit)

    fun left()

    companion object {
        const val ACTION_UPDATE = "net.seilent.funeplayer.UPDATE"
        const val TAG = "fp-update"
    }
}
