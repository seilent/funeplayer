package net.seilent.funeplayer.client

import android.os.Process
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.wire.Call
import net.seilent.funeplayer.wire.CallP
import net.seilent.funeplayer.wire.EventP
import net.seilent.funeplayer.wire.IFune
import net.seilent.funeplayer.wire.IFuneListener
import net.seilent.funeplayer.wire.ItemP
import net.seilent.funeplayer.wire.ReplyP
import net.seilent.funeplayer.wire.StateP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBinder
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UidTest {
    private class Probe : IFuneListener.Stub() {
        val seen = AtomicInteger()

        override fun attached(seq: Long) {
            seen.incrementAndGet()
        }

        override fun reply(id: Long, reply: ReplyP?) {
            seen.incrementAndGet()
        }

        override fun state(state: StateP?) {
            seen.incrementAndGet()
        }

        override fun event(seq: Long, event: EventP?) {
            seen.incrementAndGet()
        }

        override fun flow(item: ItemP?) {
            seen.incrementAndGet()
        }
    }

    @Test
    fun ifuneRefusesACallerOfAnotherUid() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val fune = IFune.Stub.asInterface(side.engine.binder)
        val probe = Probe()
        ShadowBinder.setCallingUid(Process.myUid() + 1)
        try {
            assertThrows(SecurityException::class.java) { fune.attach(probe) }
            assertThrows(SecurityException::class.java) { fune.call(probe, 1, CallP(Call.Pause)) }
            assertThrows(SecurityException::class.java) { fune.detach(probe) }
        } finally {
            ShadowBinder.setCallingUid(Process.myUid())
        }
        runCurrent()
        assertEquals(0, probe.seen.get())
        fune.attach(probe)
        fune.call(probe, 1, CallP(Call.Pause))
        runCurrent()
        assertTrue(probe.seen.get() > 0)
    }
}
