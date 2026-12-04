package net.seilent.funeplayer.engine

class FakeOffers(bitPerfect: Boolean = true, usbDirect: Boolean = true, fetch: Boolean = true) : Offers {
    @Volatile
    var bitPerfectOn = bitPerfect

    @Volatile
    var usbOn = usbDirect

    @Volatile
    var fetchOn = fetch

    override fun bitPerfect(): Boolean = bitPerfectOn

    override fun usbDirect(): Boolean = usbOn

    override fun fetch(): Boolean = fetchOn
}
