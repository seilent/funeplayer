package net.seilent.funeplayer.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OffersTest {
    @Test
    fun theMaskSetsTheWireOrdinalOfEachOfferedOutput() {
        assertEquals(1, Offers.mask(false, false))
        assertEquals(3, Offers.mask(true, false))
        assertEquals(5, Offers.mask(false, true))
        assertEquals(7, Offers.mask(true, true))
        assertTrue(Offers.All.bitPerfect() && Offers.All.usbDirect() && Offers.All.fetch())
    }
}
