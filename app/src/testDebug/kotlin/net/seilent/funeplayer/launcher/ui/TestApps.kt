package net.seilent.funeplayer.launcher.ui

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageInfo
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import org.robolectric.Shadows.shadowOf

internal fun installApps(context: Application, count: Int, first: Int = 10, label: (Int) -> String = { "A$it" }) {
    val me = Process.myUserHandle()
    shadowOf(context.getSystemService(UserManager::class.java)).addUserProfile(me)
    for (i in first until first + count) {
        val pkg = "com.example.p$i"
        val title = label(i)
        shadowOf(context.packageManager).installPackage(PackageInfo().apply {
            packageName = pkg
            longVersionCode = 1
            lastUpdateTime = 100
            applicationInfo = ApplicationInfo().apply { packageName = pkg }
        })
        val ai = ActivityInfo().apply {
            packageName = pkg
            name = "$pkg.Main"
            nonLocalizedLabel = title
            applicationInfo = ApplicationInfo().apply {
                packageName = pkg
                nonLocalizedLabel = title
            }
        }
        val statesClass = Class.forName("android.content.pm.IncrementalStatesInfo")
        val states = statesClass.getConstructor(Boolean::class.javaPrimitiveType, Float::class.javaPrimitiveType, Long::class.javaPrimitiveType).newInstance(false, 1f, 0L)
        val internalClass = Class.forName("android.content.pm.LauncherActivityInfoInternal")
        val internal = internalClass.getConstructor(ActivityInfo::class.java, statesClass, UserHandle::class.java).newInstance(ai, states, me)
        val info = LauncherActivityInfo::class.java.getDeclaredConstructor(Context::class.java, internalClass).apply { isAccessible = true }.newInstance(context, internal)
        shadowOf(context.getSystemService(LauncherApps::class.java)).addActivity(me, info)
    }
}
