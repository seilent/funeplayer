package net.seilent.funeplayer.launcher

import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.LocaleList
import android.util.LruCache
import net.seilent.funekit.kit.art.AndroidImages
import net.seilent.funekit.kit.art.Art
import net.seilent.funekit.kit.art.ArtKey
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

class IconCache(
    private val dir: File,
    private val memory: Art,
    private val size: () -> Int,
    private val token: () -> Int = { systemToken() },
    private val render: (AppEntry, Int) -> Bitmap?,
) {
    private val misses = LruCache<String, Boolean>(MISSES)
    private val locks = ConcurrentHashMap<String, Any>()
    private val current = ConcurrentHashMap<String, Set<String>>()

    fun get(app: AppEntry): Bitmap? {
        val px = size()
        val key = key(app, px)
        memory[ArtKey.Icon(key)]?.let { return AndroidImages.bitmap(it) }
        if (misses.get(key) != null) return null
        val prefix = prefix(app.user, app.pkg)
        synchronized(lock(prefix)) {
            memory[ArtKey.Icon(key)]?.let { return AndroidImages.bitmap(it) }
            val keep = current[prefix]?.contains(id(app)) ?: true
            val f = File(dir, key)
            val disk = if (f.isFile) BitmapFactory.decodeFile(f.path) else null
            val b = disk ?: render(app, px)
            if (b == null) {
                if (keep) misses.put(key, true)
                return null
            }
            if (keep) {
                if (disk == null) png(f, b)
                memory.put(ArtKey.Icon(key), AndroidImages.image(b))
            }
            return b
        }
    }

    fun cached(app: AppEntry): Bitmap? = memory[ArtKey.Icon(key(app, size()))]?.let(AndroidImages::bitmap)

    fun prune(user: Long, pkg: String, keep: List<AppEntry>) {
        val prefix = prefix(user, pkg)
        synchronized(lock(prefix)) {
            current[prefix] = keep.map { id(it) }.toSet()
            val px = size()
            val names = keep.map { key(it, px) }.toSet()
            drop(prefix) { it !in names }
            val d = File(dir, prefix)
            d.listFiles()?.filter { "$prefix${it.name}" !in names }?.forEach { it.delete() }
            if (keep.isEmpty()) d.delete()
        }
    }

    fun sweep(apps: List<AppEntry>, serials: Collection<Long>) {
        keepUsers(serials)
        val by = apps.groupBy { prefix(it.user, it.pkg) }
        for (u in dir.listFiles().orEmpty()) {
            val user = u.name.toLongOrNull() ?: continue
            for (p in u.listFiles().orEmpty()) prune(user, p.name, by[prefix(user, p.name)].orEmpty())
        }
        misses.evictAll()
    }

    private fun keepUsers(serials: Collection<Long>) {
        val keep = serials.map { it.toString() }.toSet()
        for (d in dir.listFiles().orEmpty()) {
            if (d.name in keep) continue
            val prefix = "${d.name}/"
            current.keys.filter { it.startsWith(prefix) }.forEach { current.remove(it) }
            drop(prefix) { true }
            d.deleteRecursively()
        }
    }

    fun key(app: AppEntry, px: Int = size()): String = "${prefix(app.user, app.pkg)}${sha1("${id(app)}\n$px\n${token()}\n$FORM")}.png"

    private fun drop(prefix: String, gone: (String) -> Boolean) {
        memory.keys().filter { it is ArtKey.Icon && it.key.startsWith(prefix) && gone(it.key) }.forEach { memory.remove(it) }
        misses.snapshot().keys.filter { it.startsWith(prefix) }.forEach { misses.remove(it) }
    }

    private fun lock(prefix: String): Any = locks.computeIfAbsent(prefix) { Any() }

    private fun prefix(user: Long, pkg: String) = "$user/$pkg/"

    private fun id(app: AppEntry) = "${app.cls}\n${app.version}\n${app.updated}" + if (app.icon == 0L) "" else "\n${app.icon}"

    companion object {
        private const val MISSES = 256
        private const val FORM = "square"

        fun sha1(text: String): String = MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

        fun png(f: File, b: Bitmap, sync: Boolean = false): Boolean {
            val parent = f.parentFile ?: return false
            parent.mkdirs()
            val tmp = try {
                File.createTempFile(f.nameWithoutExtension, ".tmp", parent)
            } catch (e: IOException) {
                return false
            }
            try {
                val made = tmp.outputStream().use {
                    val ok = b.compress(Bitmap.CompressFormat.PNG, 100, it)
                    if (sync) it.fd.sync()
                    ok
                }
                if (made && tmp.renameTo(f)) return true
                tmp.delete()
            } catch (e: IOException) {
                tmp.delete()
            }
            return false
        }

        fun systemToken(config: Configuration = Resources.getSystem().configuration): Int {
            val c = Configuration(config)
            c.mcc = 0
            c.mnc = 0
            c.touchscreen = Configuration.TOUCHSCREEN_UNDEFINED
            c.keyboard = Configuration.KEYBOARD_UNDEFINED
            c.navigation = Configuration.NAVIGATION_UNDEFINED
            c.orientation = Configuration.ORIENTATION_UNDEFINED
            c.screenWidthDp = Configuration.SCREEN_WIDTH_DP_UNDEFINED
            c.screenHeightDp = Configuration.SCREEN_HEIGHT_DP_UNDEFINED
            c.smallestScreenWidthDp = Configuration.SMALLEST_SCREEN_WIDTH_DP_UNDEFINED
            c.screenLayout = Configuration.SCREENLAYOUT_UNDEFINED
            c.keyboardHidden = Configuration.KEYBOARDHIDDEN_UNDEFINED
            c.hardKeyboardHidden = Configuration.HARDKEYBOARDHIDDEN_UNDEFINED
            c.navigationHidden = Configuration.NAVIGATIONHIDDEN_UNDEFINED
            c.fontScale = 0f
            c.setLocales(LocaleList.getEmptyLocaleList())
            return Build.VERSION.SDK_INT * 31 + c.hashCode()
        }
    }
}
