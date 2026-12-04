package net.seilent.funeplayer

import android.content.ComponentName
import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadManifestTest {
    @Test
    fun theDebugBuildDeclaresTheReadActivityExportedBehindDump() {
        val ctx = RuntimeEnvironment.getApplication()
        val info = ctx.packageManager.getActivityInfo(ComponentName(ctx, ReadActivity::class.java), PackageManager.GET_META_DATA)
        assertTrue(info.exported)
        assertEquals("android.permission.DUMP", info.permission)
    }
}
