package net.seilent.funeplayer.engine

class OfferSeam(private val host: () -> Offers) {
    private val lock = Any()
    private var gates: OfferGates? = null

    fun <T> build(make: () -> T): T = synchronized(lock) { make() }

    fun open(flag: Boolean, log: (String) -> Unit): OfferGates = synchronized(lock) { OfferGates(flag, log, host()).also { gates = it } }

    fun bind(core: (Int) -> Boolean, consumer: (OfferSet) -> Unit) {
        synchronized(lock) {
            val g = gates ?: return
            g.bind(core, consumer)
            g.change(host())
        }
    }

    fun changed() {
        synchronized(lock) { gates?.change(host()) }
    }
}
