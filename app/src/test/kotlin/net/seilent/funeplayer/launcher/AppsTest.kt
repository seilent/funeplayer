package net.seilent.funeplayer.launcher

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class AppsTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private val launcher = context.getSystemService(LauncherApps::class.java)
    private val users = context.getSystemService(UserManager::class.java)
    private val me = Process.myUserHandle()
    private var serial = 0L
    private lateinit var apps: Apps

    @Before
    fun setUp() {
        shadowOf(users).addUserProfile(me)
        serial = users.getSerialNumberForUser(me)
        assertEquals(me, users.getUserForSerialNumber(serial))
        install("com.example.a", 1, 100, "com.example.a.Main" to "Alpha")
        install("com.example.z", 1, 100, "com.example.z.Main" to "Zoo")
        apps = Apps(context, Handler(Looper.getMainLooper()))
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun install(pkg: String, version: Long, updated: Long, vararg activities: Pair<String, String>) {
        shadowOf(context.packageManager).installPackage(PackageInfo().apply {
            packageName = pkg
            longVersionCode = version
            lastUpdateTime = updated
            applicationInfo = ApplicationInfo().apply { packageName = pkg }
        })
        for ((cls, label) in activities) shadowOf(launcher).addActivity(me, info(pkg, cls, label))
    }

    private fun info(pkg: String, cls: String, label: String): LauncherActivityInfo {
        val ai = ActivityInfo().apply {
            packageName = pkg
            name = cls
            nonLocalizedLabel = label
            applicationInfo = ApplicationInfo().apply {
                packageName = pkg
                nonLocalizedLabel = label
            }
        }
        val statesClass = Class.forName("android.content.pm.IncrementalStatesInfo")
        val states = statesClass.getConstructor(Boolean::class.javaPrimitiveType, Float::class.javaPrimitiveType, Long::class.javaPrimitiveType).newInstance(false, 1f, 0L)
        val internalClass = Class.forName("android.content.pm.LauncherActivityInfoInternal")
        val internal = internalClass.getConstructor(ActivityInfo::class.java, statesClass, UserHandle::class.java).newInstance(ai, states, me)
        return LauncherActivityInfo::class.java.getDeclaredConstructor(Context::class.java, internalClass).apply { isAccessible = true }.newInstance(context, internal)
    }

    private fun labels() = apps.rows.value.map { it.app.label }

    private fun seed(app: AppEntry) = File(context.cacheDir, "icons/${apps.icons.key(app)}").apply {
        parentFile?.mkdirs()
        writeBytes(byteArrayOf(1))
    }

    @Test
    fun loadsEveryActivityWithItsVersion() {
        assertEquals(listOf("Alpha", "Zoo"), labels())
        assertEquals(AppEntry("com.example.a", "com.example.a.Main", serial, "Alpha", 1, 100), apps.rows.value[0].app)
    }

    @Test
    fun addedPackageReachesTheModel() {
        install("com.example.m", 1, 100, "com.example.m.Main" to "Mid")
        shadowOf(launcher).notifyPackageAdded("com.example.m")
        idle()
        assertEquals(listOf("Alpha", "Mid", "Zoo"), labels())
    }

    @Test
    fun removedPackageLeavesTheModelAndPrunesItsIcons() {
        val icon = seed(apps.rows.value[0].app)
        val other = seed(apps.rows.value[1].app)
        shadowOf(launcher).notifyPackageRemoved("com.example.a")
        idle()
        assertEquals(listOf("Zoo"), labels())
        assertFalse(icon.exists())
        assertTrue(other.exists())
    }

    @Test
    fun changedPackageReplacesItsActivitiesAndPrunesOldIcons() {
        val old = apps.rows.value[0].app
        val icon = seed(old)
        install("com.example.a", 2, 200, "com.example.a.Second" to "Beta")
        apps.callback.onPackageChanged("com.example.a", me)
        assertEquals(listOf("Alpha", "Beta", "Zoo"), labels())
        assertEquals(listOf(2L, 2L, 1L), apps.rows.value.map { it.app.version })
        assertEquals(listOf(200L, 200L, 100L), apps.rows.value.map { it.app.updated })
        assertFalse(icon.exists())
        val fresh = seed(apps.rows.value[0].app)
        apps.callback.onPackageChanged("com.example.a", me)
        assertTrue(fresh.exists())
    }

    @Test
    fun unavailableThenAvailable() {
        apps.callback.onPackagesUnavailable(arrayOf("com.example.a", "com.example.z"), me, false)
        assertEquals(emptyList<String>(), labels())
        apps.callback.onPackagesAvailable(arrayOf("com.example.a", "com.example.z"), me, false)
        assertEquals(listOf("Alpha", "Zoo"), labels())
    }

    @Test
    fun profileChangeReloadsAndDropsVanishedProfiles() {
        val gone = File(context.cacheDir, "icons/9999/com.example.a").apply { mkdirs() }
        val kept = seed(apps.rows.value[0].app)
        val stale = seed(apps.rows.value[0].app.copy(version = 0))
        install("com.example.m", 1, 100, "com.example.m.Main" to "Mid")
        context.sendBroadcast(Intent(Intent.ACTION_MANAGED_PROFILE_REMOVED))
        idle()
        assertEquals(listOf("Alpha", "Mid", "Zoo"), labels())
        assertFalse(gone.parentFile!!.exists())
        assertTrue(kept.exists())
        assertFalse(stale.exists())
    }

    @Test
    fun localeChangeReloads() {
        install("com.example.m", 1, 100, "com.example.m.Main" to "Mid")
        context.sendBroadcast(Intent(Intent.ACTION_LOCALE_CHANGED))
        idle()
        assertEquals(listOf("Alpha", "Mid", "Zoo"), labels())
    }

    @Test
    fun eachEntryCarriesItsFirstInstallTime() {
        shadowOf(context.packageManager).installPackage(PackageInfo().apply {
            packageName = "com.example.b"
            longVersionCode = 1
            lastUpdateTime = 300
            firstInstallTime = 200
            applicationInfo = ApplicationInfo().apply { packageName = "com.example.b" }
        })
        shadowOf(launcher).addActivity(me, info("com.example.b", "com.example.b.Main", "Beta"))
        context.sendBroadcast(Intent(Intent.ACTION_LOCALE_CHANGED))
        idle()
        assertEquals(200L, apps.rows.value.first { it.app.pkg == "com.example.b" }.app.installed)
    }

    @Test
    fun anAdaptiveIconDrawsItsLayerViewportIntoTheWholeSquareWithNoMask() {
        val layer = Bitmap.createBitmap(LAYER, LAYER, Bitmap.Config.ARGB_8888)
        for (i in VIEW_FIRST..VIEW_LAST) {
            for ((x, y) in listOf(VIEW_FIRST to i, VIEW_LAST to i, i to VIEW_FIRST, i to VIEW_LAST)) layer.setPixel(x, y, MARK)
        }
        for (i in OUTSIDE..VIEW_LAST) {
            layer.setPixel(OUTSIDE, i, OUT)
            layer.setPixel(i, OUTSIDE, OUT)
        }
        val fg = BitmapDrawable(context.resources, layer).apply { isFilterBitmap = false }
        val icon = AdaptiveIconDrawable(ColorDrawable(OPAQUE), fg)
        val masked = Bitmap.createBitmap(ICON, ICON, Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, ICON, ICON)
        icon.draw(Canvas(masked))
        assertEquals("the platform mask cuts the corner", 0, Color.alpha(masked.getPixel(0, 0)))
        val b = Apps.square(icon, ICON)
        val last = ICON - 1
        for ((x, y) in listOf(0 to 0, last to 0, 0 to last, last to last)) assertEquals("$x,$y", 255, Color.alpha(b.getPixel(x, y)))
        for ((x, y) in listOf(0 to MID, MID to 0, MARK_END to MID, MID to MARK_END)) assertEquals("mark $x,$y", MARK, b.getPixel(x, y))
        for ((x, y) in listOf(1 to MID, MID to 1, last to MID, MID to last)) assertEquals("ground $x,$y", OPAQUE, b.getPixel(x, y))
        for (y in 0 until ICON) for (x in 0 until ICON) assertTrue("outside the viewport at $x,$y", b.getPixel(x, y) != OUT)
    }

    @Test
    fun aLegacyIconDrawsUnchanged() {
        val src = Bitmap.createBitmap(ICON, ICON, Bitmap.Config.ARGB_8888)
        Canvas(src).drawRoundRect(INSET, INSET, ICON - INSET, ICON - INSET, RADIUS, RADIUS, Paint().apply { color = OPAQUE })
        src.setPixel(ICON / 2, ICON / 2, HALF_ALPHA)
        val b = Apps.square(BitmapDrawable(context.resources, src), ICON)
        assertTrue(b.sameAs(src))
    }

    private companion object {
        const val ICON = 99
        const val LAYER = 108
        const val VIEW_FIRST = 18
        const val VIEW_LAST = 89
        const val OUTSIDE = 17
        const val MID = 49
        const val MARK_END = 97
        const val MARK = 0xFFCC3300.toInt()
        const val OUT = 0xFF00CC66.toInt()
        const val INSET = 4f
        const val RADIUS = 20f
        const val OPAQUE = 0xFF336699.toInt()
        const val HALF_ALPHA = 0x80FFFFFF.toInt()
    }
}
