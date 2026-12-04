package net.seilent.funeplayer

import android.content.ComponentName
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeRoleTest {
    private val app = RuntimeEnvironment.getApplication()

    @Test
    fun aBuildWithTheHomeAliasIsOfferedAsHome() {
        assertTrue(HomeRole.offered(app))
    }

    @Test
    fun aBuildWithoutTheHomeAliasIsNotOffered() {
        shadowOf(app.packageManager).removeActivity(ComponentName(app, "${app.packageName}.Home"))
        assertFalse(HomeRole.offered(app))
    }
}
