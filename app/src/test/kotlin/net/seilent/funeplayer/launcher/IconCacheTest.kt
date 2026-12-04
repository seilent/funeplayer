package net.seilent.funeplayer.launcher

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.os.LocaleList
import net.seilent.funekit.kit.art.Art
import net.seilent.funekit.kit.art.ArtKey
import net.seilent.funekit.api.ArtRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class IconCacheTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private var renders = 0
    private var draw = true
    private var px = 48
    private var token = 1
    private val app = AppEntry("com.example.a", "com.example.a.Main", 0, "A", 1, 1000)

    private fun cache(art: Art = Art(1 shl 20)) = IconCache(tmp.root, art, { px }, { token }) { _, size ->
        renders++
        if (draw) Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) } else null
    }

    private fun dir(user: Long = 0) = File(tmp.root, "$user/${app.pkg}")

    private fun files(user: Long = 0) = dir(user).list()?.sorted().orEmpty()

    private fun name(c: IconCache, a: AppEntry) = c.key(a).substringAfterLast('/')

    @Test
    fun memoryThenDiskHit() {
        val c = cache()
        val first = c.get(app)
        assertSame(first, c.get(app))
        assertEquals(1, renders)
        val b = cache().get(app)
        assertEquals(1, renders)
        assertEquals(48, b?.width)
        assertEquals(Color.RED, b?.getPixel(10, 10))
        assertEquals(listOf(name(c, app)), files())
    }

    @Test
    fun coversPutInTheSharedArtEvictTheIconFromMemoryAndItComesBackFromDisk() {
        val tile = px * px * 4
        val art = Art(2 * tile)
        val c = cache(art)
        val first = c.get(app)
        assertSame(first, c.cached(app))
        art.put(ArtKey.Cover(ArtRef.Cover(1, "cover"), px), Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888))
        art.put(ArtKey.Cover(ArtRef.Cover(2, "cover"), px), Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888))
        assertNull(c.cached(app))
        assertEquals(Color.RED, c.get(app)?.getPixel(10, 10))
        assertEquals(1, renders)
    }

    @Test
    fun versionCodeChangeRendersAgainAndPruneDropsTheOld() {
        val c = cache()
        c.get(app)
        val next = app.copy(version = 2)
        c.get(next)
        assertEquals(2, renders)
        assertEquals(2, files().size)
        c.prune(0, app.pkg, listOf(next))
        assertEquals(listOf(name(c, next)), files())
        c.get(next)
        assertEquals(2, renders)
    }

    @Test
    fun lastUpdateTimeChangeRendersAgainAndPruneDropsTheOld() {
        val c = cache()
        c.get(app)
        val next = app.copy(updated = 2000)
        c.get(next)
        assertEquals(2, renders)
        c.prune(0, app.pkg, listOf(next))
        assertEquals(listOf(name(c, next)), files())
        cache().get(next)
        assertEquals(2, renders)
    }

    @Test
    fun aLateGetAfterPruneCachesNothing() {
        val c = cache()
        val next = app.copy(version = 2)
        c.prune(0, app.pkg, listOf(next))
        assertEquals(48, c.get(app)?.width)
        assertEquals(emptyList<String>(), files())
        c.get(app)
        assertEquals(2, renders)
        c.get(next)
        c.get(next)
        assertEquals(3, renders)
        assertEquals(listOf(name(c, next)), files())
    }

    @Test
    fun aLateGetAfterRemovalCachesNothing() {
        val c = cache()
        c.get(app)
        c.prune(0, app.pkg, emptyList())
        c.get(app)
        assertEquals(2, renders)
        assertFalse(dir().exists())
    }

    @Test
    fun aNullRenderIsRememberedUntilThePackageChanges() {
        draw = false
        val c = cache()
        assertNull(c.get(app))
        assertNull(c.get(app))
        assertEquals(1, renders)
        draw = true
        c.prune(0, app.pkg, listOf(app))
        assertEquals(48, c.get(app)?.width)
        assertEquals(2, renders)
    }

    @Test
    fun removedPackageClearsOnlyItsProfile() {
        val c = cache()
        val work = app.copy(user = 10)
        c.get(app)
        c.get(work)
        c.prune(0, app.pkg, emptyList())
        assertFalse(dir().exists())
        assertTrue(dir(10).exists())
        c.get(work)
        assertEquals(2, renders)
    }

    @Test
    fun vanishedProfilesAreDropped() {
        val c = cache()
        val work = app.copy(user = 10)
        c.get(app)
        c.get(work)
        c.sweep(listOf(app, work), listOf(0))
        assertTrue(dir().exists())
        assertFalse(File(tmp.root, "10").exists())
        c.get(work)
        c.get(app)
        assertEquals(3, renders)
    }

    @Test
    fun sizeIsReadPerGet() {
        val c = cache()
        assertEquals(48, c.get(app)?.width)
        px = 96
        assertEquals(96, c.get(app)?.width)
        assertEquals(2, renders)
    }

    @Test
    fun systemIconStateIsPartOfTheKey() {
        val c = cache()
        val before = c.key(app)
        c.get(app)
        token = 2
        assertNotEquals(before, c.key(app))
        c.get(app)
        assertEquals(2, renders)
    }

    @Test
    fun sweepDropsStaleFilesUnderKeptProfiles() {
        val c = cache()
        val next = app.copy(version = 2)
        val other = AppEntry("com.example.gone", "com.example.gone.Main", 0, "G", 1, 1000)
        c.get(app)
        c.get(next)
        c.get(other)
        c.sweep(listOf(next), listOf(0))
        assertEquals(listOf(name(c, next)), files())
        assertFalse(File(tmp.root, "0/com.example.gone").exists())
        c.get(next)
        assertEquals(3, renders)
    }

    @Test
    fun sweepClearsRememberedMisses() {
        draw = false
        val c = cache()
        assertNull(c.get(app))
        draw = true
        assertNull(c.get(app))
        c.sweep(listOf(app), listOf(0))
        assertEquals(48, c.get(app)?.width)
        assertEquals(2, renders)
    }

    @Test
    fun systemTokenIsStable() {
        assertEquals(IconCache.systemToken(), IconCache.systemToken())
    }

    @Test
    fun systemTokenIgnoresVolatileFieldsAndFollowsIconState() {
        val base = Configuration().apply {
            densityDpi = 420
            uiMode = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_NO
        }
        val moved = Configuration(base).apply {
            mcc = 440
            mnc = 10
            touchscreen = Configuration.TOUCHSCREEN_FINGER
            keyboard = Configuration.KEYBOARD_QWERTY
            navigation = Configuration.NAVIGATION_DPAD
            orientation = Configuration.ORIENTATION_LANDSCAPE
            screenWidthDp = 900
            screenHeightDp = 400
            smallestScreenWidthDp = 400
            screenLayout = Configuration.SCREENLAYOUT_SIZE_NORMAL
            keyboardHidden = Configuration.KEYBOARDHIDDEN_YES
            hardKeyboardHidden = Configuration.HARDKEYBOARDHIDDEN_YES
            navigationHidden = Configuration.NAVIGATIONHIDDEN_YES
            fontScale = 1.3f
            setLocales(LocaleList(Locale.JAPAN))
        }
        assertEquals(IconCache.systemToken(base), IconCache.systemToken(moved))
        assertNotEquals(IconCache.systemToken(base), IconCache.systemToken(Configuration(base).apply { densityDpi = 480 }))
        val night = Configuration(base).apply { uiMode = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES }
        assertNotEquals(IconCache.systemToken(base), IconCache.systemToken(night))
    }
}
