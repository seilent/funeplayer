package net.seilent.funeplayer.wire;

import net.seilent.funeplayer.wire.EventP;
import net.seilent.funeplayer.wire.ItemP;
import net.seilent.funeplayer.wire.ReplyP;
import net.seilent.funeplayer.wire.StateP;

oneway interface IFuneListener {
    void attached(long seq);
    void reply(long id, in ReplyP reply);
    void state(in StateP state);
    void event(long seq, in EventP event);
    void flow(in ItemP item);
}
