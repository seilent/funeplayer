package net.seilent.funeplayer

import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BitPerfectShownTest {
    @Test
    fun theDebugBuildShowsBitPerfect() {
        assertTrue(RuntimeEnvironment.getApplication().resources.getBoolean(net.seilent.funeplayer.engine.R.bool.bit_perfect_offered))
    }
}
