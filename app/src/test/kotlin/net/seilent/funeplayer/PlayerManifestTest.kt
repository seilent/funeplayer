package net.seilent.funeplayer

import android.content.ComponentName
import android.content.Intent
import android.content.pm.FeatureInfo
import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayerManifestTest {
    @Test
    @Suppress("DEPRECATION")
    fun theEngineComponentsRunInPlayerAndOnlyThePlaybackServiceIsExported() {
        val ctx = RuntimeEnvironment.getApplication()
        val pm = ctx.packageManager
        val fune = pm.getServiceInfo(ComponentName(ctx, FUNE), 0)
        val playback = pm.getServiceInfo(ComponentName(ctx, PLAYBACK), 0)
        val provider = pm.getProviderInfo(ComponentName(ctx, PROVIDER), 0)
        assertFalse(fune.exported)
        assertTrue(playback.exported)
        assertFalse(provider.exported)
        val player = ctx.packageName + PLAYER
        assertEquals(listOf(player, player, player), listOf(fune.processName, playback.processName, provider.processName))
        assertEquals(ctx.packageName + LIBRARY, provider.authority)
    }

    @Test
    @Suppress("DEPRECATION")
    fun theMediaButtonReceiverRunsInPlayerAndTheForegroundPermissionsAreAsked() {
        val ctx = RuntimeEnvironment.getApplication()
        val pm = ctx.packageManager
        val receiver = pm.getReceiverInfo(ComponentName(ctx, BUTTONS), 0)
        assertTrue(receiver.exported)
        assertEquals(ctx.packageName + PLAYER, receiver.processName)
        val asked = pm.getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty().toSet()
        assertTrue(asked.containsAll(listOf(FOREGROUND, FOREGROUND_MEDIA, MODIFY_AUDIO)))
    }

    @Test
    @Suppress("DEPRECATION")
    fun thePlaybackServiceTakesTheLibraryAndBrowserActionsAndTheExportedComponentsAreEnabled() {
        val ctx = RuntimeEnvironment.getApplication()
        val pm = ctx.packageManager
        for (action in listOf(LIBRARY_SERVICE, BROWSER_SERVICE)) {
            val found = pm.queryIntentServices(Intent(action).setPackage(ctx.packageName), 0).map { it.serviceInfo.name }
            assertEquals(listOf(PLAYBACK), found)
        }
        val buttons = pm.queryBroadcastReceivers(Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(ctx.packageName), 0).map { it.activityInfo.name }
        assertEquals(listOf(BUTTONS), buttons)
        val flags = PackageManager.MATCH_DISABLED_COMPONENTS
        assertTrue(pm.getServiceInfo(ComponentName(ctx, PLAYBACK), flags).enabled)
        assertTrue(pm.getReceiverInfo(ComponentName(ctx, BUTTONS), flags).enabled)
    }

    @Test
    @Suppress("DEPRECATION")
    fun theUsbHostFeatureIsOptionalAndTheWakeLockIsAsked() {
        val ctx = RuntimeEnvironment.getApplication()
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS or PackageManager.GET_CONFIGURATIONS)
        assertTrue(WAKE_LOCK in info.requestedPermissions.orEmpty())
        val usb = info.reqFeatures.orEmpty().firstOrNull { it.name == USB_HOST }
        assertTrue(usb != null && usb.flags and FeatureInfo.FLAG_REQUIRED == 0)
    }

    private companion object {
        const val WAKE_LOCK = "android.permission.WAKE_LOCK"
        const val USB_HOST = "android.hardware.usb.host"
        const val FUNE = "net.seilent.funeplayer.engine.FuneService"
        const val PLAYBACK = "net.seilent.funeplayer.engine.PlaybackService"
        const val PROVIDER = "net.seilent.funeplayer.engine.LibraryProvider"
        const val BUTTONS = "androidx.media3.session.MediaButtonReceiver"
        const val FOREGROUND = "android.permission.FOREGROUND_SERVICE"
        const val FOREGROUND_MEDIA = "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK"
        const val MODIFY_AUDIO = "android.permission.MODIFY_AUDIO_SETTINGS"
        const val LIBRARY_SERVICE = "androidx.media3.session.MediaLibraryService"
        const val BROWSER_SERVICE = "android.media.browse.MediaBrowserService"
        const val PLAYER = ":player"
        const val LIBRARY = ".library"
    }
}
