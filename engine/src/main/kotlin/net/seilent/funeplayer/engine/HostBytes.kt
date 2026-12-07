package net.seilent.funeplayer.engine

object HostBytes {
    fun CoreCodec.Out.routeAnswer(a: RouteAnswer) {
        flag(a.ok)
        int(a.enc.ordinal)
        int(a.device)
        int(a.fmt.enc.ordinal)
        int(a.fmt.rate)
        int(a.fmt.channels)
    }

    fun routeBytes(a: RouteAnswer): ByteArray = CoreCodec.encode { routeAnswer(a) }

    fun dacBytes(a: DacAnswer): ByteArray = CoreCodec.encode {
        text(a.why)
        text(a.name)
        int(a.vendor)
        int(a.product)
        text(a.serial)
        int(a.fd)
        int(a.desc.size)
        raw(a.desc)
        int(a.ifaces.size)
        for (i in a.ifaces) int(i)
    }
}

enum class RouteEnc { None, I16, I24Packed, I32 }

data class RouteFmt(val enc: RouteEnc, val rate: Int, val channels: Int)

data class RouteAnswer(val ok: Boolean, val enc: RouteEnc, val device: Int, val fmt: RouteFmt) {
    companion object {
        val MIXER = RouteAnswer(true, RouteEnc.None, -1, RouteFmt(RouteEnc.None, 0, 0))
    }
}
