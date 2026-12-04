package net.seilent.funeplayer.wire;

import net.seilent.funeplayer.wire.CallP;
import net.seilent.funeplayer.wire.IFuneListener;

oneway interface IFune {
    void attach(IFuneListener listener);
    void detach(IFuneListener listener);
    void call(IFuneListener listener, long id, in CallP call);
}
