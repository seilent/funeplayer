package net.seilent.funeplayer.engine

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import net.seilent.funekit.fake.Fake
import net.seilent.funekit.fake.SetFile
import net.seilent.funekit.fake.read

internal object Natives {
    fun of(context: Context, scope: CoroutineScope, clock: () -> Long, leaseMs: Long, gates: OfferGates): Native =
        if (CoreFile.fake(context.filesDir)) {
            FakeNative(Fake(scope, clock, SetFile.read(context.filesDir), 0, leaseMs), scope, context.cacheDir)
        } else {
            JniNative(context, leaseMs, gates)
        }
}
