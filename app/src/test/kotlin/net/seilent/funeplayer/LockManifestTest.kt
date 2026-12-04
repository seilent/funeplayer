package net.seilent.funeplayer

import android.content.ComponentName
import android.content.pm.ActivityInfo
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
@Config(sdk = [27, 35])
class LockManifestTest {
    private val ctx = RuntimeEnvironment.getApplication()

    private fun flag(name: String): Int = ActivityInfo::class.java.getField(name).getInt(null)

    @Test
    fun theLockShowsWhenLockedTurnsNoScreenOnAndIsAnUnexportedTranslucentPortraitSingleTaskOutOfRecents() {
        val pm = ctx.packageManager
        val a = pm.getActivityInfo(ComponentName(ctx, LockActivity::class.java), 0)
        val main = pm.getActivityInfo(ComponentName(ctx, MainActivity::class.java), 0)
        assertTrue(a.flags and flag("FLAG_SHOW_WHEN_LOCKED") != 0)
        assertEquals(0, a.flags and flag("FLAG_TURN_SCREEN_ON"))
        assertFalse(a.exported)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TASK, a.launchMode)
        assertEquals("net.seilent.funeplayer.lock", a.taskAffinity)
        assertTrue(a.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0)
        assertEquals(0, a.flags and ActivityInfo.FLAG_NO_HISTORY)
        assertEquals(android.R.style.Theme_Translucent_NoTitleBar, a.theme)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, a.screenOrientation)
        assertEquals(main.configChanges, a.configChanges)
        assertEquals(ctx.packageName, a.processName)
    }

    @Test
    fun noOtherActivityShowsWhenLocked() {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_ACTIVITIES or PackageManager.MATCH_DISABLED_COMPONENTS)
        val shown = info.activities.orEmpty().filter { it.flags and flag("FLAG_SHOW_WHEN_LOCKED") != 0 }.map { it.name }
        assertEquals(listOf(LockActivity::class.java.name), shown)
    }
}
