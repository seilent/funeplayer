package net.seilent.funeplayer.engine

import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BitPerfectShownTest {
    @Test
    fun theEngineDefaultHidesBitPerfect() {
        assertFalse(RuntimeEnvironment.getApplication().resources.getBoolean(R.bool.bit_perfect_offered))
    }
}
