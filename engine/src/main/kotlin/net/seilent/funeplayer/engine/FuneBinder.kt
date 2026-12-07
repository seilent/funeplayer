package net.seilent.funeplayer.engine

import android.os.Binder
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import net.seilent.funeplayer.engine.Push.Attached
import net.seilent.funeplayer.engine.Push.Changed
import net.seilent.funeplayer.engine.Push.Evented
import net.seilent.funeplayer.engine.Push.Replied
import net.seilent.funeplayer.engine.Push.Stated
import net.seilent.funeplayer.wire.CallP
import net.seilent.funeplayer.wire.EventP
import net.seilent.funeplayer.wire.IFune
import net.seilent.funeplayer.wire.IFuneListener
import net.seilent.funeplayer.wire.ItemP
import net.seilent.funeplayer.wire.ReplyP
import net.seilent.funeplayer.wire.StateP

class FuneBinder(private val engine: FuneEngine) : IFune.Stub() {
    override fun attach(listener: IFuneListener?) {
        ours()
        if (listener != null) engine.attach(listener.asBinder(), Sink(listener))
    }

    override fun detach(listener: IFuneListener?) {
        ours()
        if (listener != null) engine.detach(listener.asBinder())
    }

    override fun call(listener: IFuneListener?, id: Long, call: CallP?) {
        ours()
        if (listener != null && call != null) engine.ask(listener.asBinder(), id, call.value)
    }

    private fun ours() {
        val uid = Binder.getCallingUid()
        if (uid != Process.myUid()) throw SecurityException("uid $uid refused")
    }

    private inner class Sink(private val listener: IFuneListener) : PeerSink, IBinder.DeathRecipient {
        private val binder: IBinder = listener.asBinder()

        override fun link(): Boolean = try {
            binder.linkToDeath(this, 0)
            true
        } catch (x: RemoteException) {
            false
        }

        override fun unlink() {
            runCatching { binder.unlinkToDeath(this, 0) }
        }

        override fun binderDied() {
            engine.gone(binder)
        }

        override fun send(p: Push): Sent = try {
            when (p) {
                is Attached -> listener.attached(p.seq)
                is Replied -> listener.reply(p.id, ReplyP(p.reply))
                is Stated -> listener.state(StateP(p.state))
                is Evented -> listener.event(p.seq, EventP(p.event))
                is Changed -> listener.flow(ItemP(p.item))
            }
            Sent.Ok
        } catch (x: RemoteException) {
            if (x is DeadObjectException && !binder.isBinderAlive) Sent.Gone else Sent.Retry
        }
    }
}
