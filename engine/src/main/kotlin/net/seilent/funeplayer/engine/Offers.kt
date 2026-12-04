package net.seilent.funeplayer.engine

import net.seilent.funekit.api.engine.Output
import net.seilent.funekit.artist.Http

interface Offers {
    fun bitPerfect(): Boolean

    fun usbDirect(): Boolean

    fun fetch(): Boolean

    object All : Offers {
        override fun bitPerfect(): Boolean = true

        override fun usbDirect(): Boolean = true

        override fun fetch(): Boolean = true
    }

    companion object {
        fun mask(bitPerfect: Boolean, usb: Boolean): Int =
            bit(Output.System) or (if (bitPerfect) bit(Output.BitPerfect) else 0) or (if (usb) bit(Output.Usb) else 0)

        private fun bit(o: Output): Int = 1 shl o.ordinal
    }
}

data class OfferSet(val bitPerfect: Boolean, val usb: Boolean, val fetch: Boolean)

class OfferGates(private val flag: Boolean, http: Http, private val log: (String) -> Unit, first: Offers) {
    @Volatile
    var now: OfferSet = read(first)
        private set

    val bitPerfect: () -> Boolean = { now.bitPerfect }
    val usbDirect: () -> Boolean = { now.usb }
    val fetching: () -> Boolean = { now.fetch }
    val fetch: Http = OfferedHttp(http, fetching, log)
    val plain: Http = http

    private var pushed = mask()
    private var core: ((Int) -> Boolean)? = null
    private var consumer: (OfferSet) -> Unit = {}

    fun mask(): Int = maskOf(now)

    fun bind(core: (Int) -> Boolean, consumer: (OfferSet) -> Unit) {
        this.core = core
        this.consumer = consumer
        if (push(core, now)) consumer(now)
    }

    fun change(o: Offers) {
        val next = read(o)
        val core = core
        if (core == null) {
            now = next
            return
        }
        if (next == now) return
        val kept = OfferSet(now.bitPerfect && next.bitPerfect, now.usb && next.usb, now.fetch && next.fetch)
        if (kept != now) {
            push(core, kept)
            now = kept
            consumer(kept)
        }
        if (next != kept) {
            now = next
            push(core, next)
            consumer(next)
        }
    }

    private fun push(core: (Int) -> Boolean, s: OfferSet): Boolean {
        val m = maskOf(s)
        if (m == pushed) return false
        pushed = m
        if (!core(m)) log("offers: the core did not take $m")
        return true
    }

    private fun maskOf(s: OfferSet): Int = Offers.mask(s.bitPerfect, s.usb)

    private fun read(o: Offers): OfferSet = OfferSet(flag && o.bitPerfect(), o.usbDirect(), o.fetch())
}
