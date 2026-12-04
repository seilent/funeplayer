package net.seilent.funeplayer.engine

import android.content.Context
import kotlinx.coroutines.CoroutineScope

internal object Natives {
    @Suppress("UNUSED_PARAMETER")
    fun of(context: Context, scope: CoroutineScope, clock: () -> Long, leaseMs: Long, gates: OfferGates): Native = JniNative(context, leaseMs, gates)
}
