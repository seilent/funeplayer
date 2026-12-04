package net.seilent.funeplayer

import android.content.Intent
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
class UsbAskManifestTest {
    @Test
    @Suppress("DEPRECATION")
    fun theDebugBuildAsksTheMicrophoneAndTakesTheAudioAttachInItsAttachActivity() {
        val ctx = RuntimeEnvironment.getApplication()
        val pm = ctx.packageManager
        val asked = pm.getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty().toSet()
        assertTrue(RECORD_AUDIO in asked)
        val found = pm.queryIntentActivities(Intent(ATTACHED).setPackage(ctx.packageName), PackageManager.GET_META_DATA)
        assertEquals(listOf(ATTACH), found.map { it.activityInfo.name })
        assertTrue(found.single().activityInfo.metaData?.getInt(ATTACHED, 0) != 0)
    }

    private companion object {
        const val RECORD_AUDIO = "android.permission.RECORD_AUDIO"
        const val ATTACHED = "android.hardware.usb.action.USB_DEVICE_ATTACHED"
        const val ATTACH = "net.seilent.funeplayer.UsbAttach"
    }
}
