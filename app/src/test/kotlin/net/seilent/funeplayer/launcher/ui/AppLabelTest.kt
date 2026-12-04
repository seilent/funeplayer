package net.seilent.funeplayer.launcher.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppLabelTest {
    @Test
    fun aPackageNotVisibleShowsItsName() {
        assertEquals(GONE, appLabel(RuntimeEnvironment.getApplication(), GONE))
    }

    private companion object {
        const val GONE = "com.example.gone"
    }
}
