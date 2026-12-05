package net.seilent.funeplayer.ui.settings

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

data class Offered(
    val saver: Boolean = true,
    val mv: Boolean = true,
    val fetch: Boolean = true,
    val usb: Boolean = true,
)

object AppOffers {
    var offered by mutableStateOf(Offered())

    @Volatile
    var onWithheld: ((Context) -> Unit)? = null
}
