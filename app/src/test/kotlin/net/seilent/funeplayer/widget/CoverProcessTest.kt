package net.seilent.funeplayer.widget

import net.seilent.funeplayer.SafeHome
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverProcessTest {
    @Test
    fun theCoverPushStartsInThePlayerProcessOnly() {
        assertTrue(SafeHome.player("net.seilent.funeplayer", "net.seilent.funeplayer:player"))
        assertFalse(SafeHome.player("net.seilent.funeplayer", "net.seilent.funeplayer"))
        assertFalse(SafeHome.player("net.seilent.funeplayer", null))
    }
}
