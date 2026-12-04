package net.seilent.funeplayer.widget

import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import net.seilent.funeplayer.CoverActivity
import net.seilent.funeplayer.MainActivity
import net.seilent.funeplayer.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class CoverManifestTest {
    private val ctx = RuntimeEnvironment.getApplication()
    private val flags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.GET_META_DATA

    @Test
    @Config(sdk = [35])
    @Suppress("DEPRECATION")
    fun theReceiverRunsInPlayerUnexportedWithItsProviderMetaData() {
        val r = ctx.packageManager.getReceiverInfo(ComponentName(ctx, CoverWidget::class.java), flags)
        assertFalse(r.exported)
        assertEquals(ctx.packageName + ":player", r.processName)
        assertEquals(R.xml.cover_widget_info, r.metaData.getInt("android.appwidget.provider"))
        assertEquals(R.xml.cover_widget_samsung, r.metaData.getInt("com.samsung.android.appwidget.provider"))
        assertEquals("true", r.metaData.get("com.samsung.android.sdk.subscreen.widget.support_visibility_callback").toString())
        for (action in listOf("android.appwidget.action.APPWIDGET_UPDATE", CoverWidget.PAUSE)) {
            val found = ctx.packageManager.queryBroadcastReceivers(Intent(action).setPackage(ctx.packageName), PackageManager.MATCH_DISABLED_COMPONENTS)
            assertEquals(action, listOf(CoverWidget::class.java.name), found.map { it.activityInfo.name })
        }
    }

    @Test
    @Config(sdk = [28, 35])
    fun theReceiverIsEnabledFromApi31() {
        assertEquals(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S, ctx.resources.getBoolean(R.bool.cover_widget))
    }

    @Test
    @Config(sdk = [35])
    fun theCoverActivityIsAnUnexportedSingleTaskOfItsOwnAffinityKeptOutOfRecents() {
        val pm = ctx.packageManager
        val a = pm.getActivityInfo(ComponentName(ctx, CoverActivity::class.java), 0)
        val main = pm.getActivityInfo(ComponentName(ctx, MainActivity::class.java), 0)
        assertFalse(a.exported)
        assertEquals("net.seilent.funeplayer.cover", a.taskAffinity)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TASK, a.launchMode)
        assertEquals(CONFIG_CHANGES, main.configChanges)
        assertEquals(main.configChanges, a.configChanges)
        assertTrue(a.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0)
        assertEquals(RESIZEABLE, ActivityInfo::class.java.getField("resizeMode").getInt(a))
        assertEquals(ctx.packageName, a.processName)
        for (i in listOf(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))) {
            val found = pm.queryIntentActivities(i.setPackage(ctx.packageName), PackageManager.MATCH_DISABLED_COMPONENTS)
            assertFalse(i.toString(), found.any { it.activityInfo.name == CoverActivity::class.java.name })
        }
    }

    private companion object {
        const val CONFIG_CHANGES = 0x50007fff
        const val RESIZEABLE = 2
    }
}
