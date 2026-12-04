package net.seilent.funeplayer

import androidx.activity.ComponentActivity
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import net.seilent.funekit.fake.Fake
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.launcher.ui.LauncherModels

private const val LEASE_MS = 60_000L
private const val NANOS_MS = 1_000_000L

internal fun frozenFake(set: FakeSet, sched: TestCoroutineScheduler = TestCoroutineScheduler()): Fake {
    return Fake(CoroutineScope(StandardTestDispatcher(sched)), { sched.currentTime * NANOS_MS }, set, 0L, LEASE_MS)
}

internal fun npInline(activity: ComponentActivity) {
    ViewModelProvider(activity)[LauncherModels::class.java].music.np.workContext = Dispatchers.Unconfined
}
