package net.seilent.funeplayer

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

data class Crashes(val count: Int = 0, val safe: Long = NONE, val settings: Boolean = false, val version: Long = NONE) {
    fun crashed(upMs: Long, version: Long): Crashes {
        if (safe == version) return copy(settings = true, version = version)
        val base = if (this.version == version) count else 0
        val n = if (upMs < WINDOW_MS) base + 1 else 0
        return Crashes(n, if (n >= CRASHES) version else safe, settings, version)
    }

    fun started(version: Long): Crashes {
        val stale = (safe != NONE && safe != version) || (this.version != NONE && this.version != version)
        return if (stale) Crashes(version = version) else this
    }

    fun survived(): Crashes = copy(count = 0)

    fun safeAt(version: Long): Boolean = safe != NONE && safe == version

    fun encode(): String = "$count $safe $settings $version"

    companion object {
        const val NONE = -1L
        const val WINDOW_MS = 60_000L
        const val CRASHES = 2

        fun decode(s: String?): Crashes {
            val p = s?.trim()?.split(' ') ?: return Crashes()
            if (p.size != 4) return Crashes()
            val count = p[0].toIntOrNull() ?: return Crashes()
            val safe = p[1].toLongOrNull() ?: return Crashes()
            val version = p[3].toLongOrNull() ?: return Crashes()
            return Crashes(count, safe, p[2] == "true", version)
        }
    }
}

class Start(val safe: Boolean, val settings: Boolean)

object SafeHome {
    private const val FILE = "crashes"
    private const val TMP = ".tmp"
    private const val PLAYER = ":player"
    private var startedAt = 0L

    fun main(packageName: String, process: String?): Boolean = process == packageName

    fun player(packageName: String, process: String?): Boolean = process == "$packageName$PLAYER"

    fun processName(cmdline: String): String = cmdline.substringBefore('\u0000').trim()

    internal fun process(): String? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        Application.getProcessName()
    } else {
        try {
            processName(File("/proc/self/cmdline").readText())
        } catch (e: IOException) {
            null
        }
    }

    @Suppress("DEPRECATION")
    fun version(context: Context): Long = try {
        val p = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) p.longVersionCode else p.versionCode.toLong()
    } catch (e: PackageManager.NameNotFoundException) {
        Crashes.NONE
    }

    private fun file(context: Context) = File(context.noBackupFilesDir, FILE)

    @Synchronized
    fun read(context: Context): Crashes = try {
        Crashes.decode(file(context).takeIf { it.isFile }?.readText())
    } catch (e: IOException) {
        Crashes()
    }

    @Synchronized
    fun write(context: Context, c: Crashes) {
        if (read(context) == c && file(context).isFile) return
        val f = file(context)
        val dir = f.parentFile ?: return
        val tmp = try {
            File.createTempFile(FILE, TMP, dir)
        } catch (e: IOException) {
            return
        }
        try {
            FileOutputStream(tmp).use {
                it.write(c.encode().toByteArray())
                it.fd.sync()
            }
            if (!tmp.renameTo(f)) tmp.delete()
        } catch (e: IOException) {
            tmp.delete()
        }
    }

    @Synchronized
    fun update(context: Context, change: (Crashes) -> Crashes): Crashes {
        val c = change(read(context))
        write(context, c)
        return c
    }

    fun install(app: Application) {
        if (!main(app.packageName, process())) return
        startedAt = SystemClock.elapsedRealtime()
        val version = version(app)
        val chained = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                if ((app as? FuneApp)?.resumed != Resumed.Cover) update(app) { it.crashed(SystemClock.elapsedRealtime() - startedAt, version) }
            } catch (x: Throwable) {
            } finally {
                chained?.uncaughtException(t, e)
            }
        }
        Handler(Looper.getMainLooper()).postDelayed({ update(app) { it.survived() } }, Crashes.WINDOW_MS)
    }

    fun start(context: Context): Start {
        val version = version(context)
        var out = Start(false, false)
        update(context) { was ->
            val c = was.started(version)
            out = Start(c.safeAt(version), c.settings)
            c.copy(settings = false)
        }
        return out
    }

    fun safe(context: Context): Boolean = read(context).safeAt(version(context))

    fun retry(context: Context) = write(context, Crashes(version = version(context)))
}
