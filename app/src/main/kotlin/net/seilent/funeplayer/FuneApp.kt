package net.seilent.funeplayer

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import net.seilent.funekit.core.Host
import net.seilent.funekit.core.JvmSys
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.Scheme
import net.seilent.funekit.screens.host.IdleClock
import net.seilent.funeplayer.engine.Engines
import net.seilent.funeplayer.launcher.Prefs
import net.seilent.funeplayer.ui.settings.Look
import net.seilent.funeplayer.widget.CoverPush

enum class Resumed { None, Main, Cover, Lock }

open class FuneApp : Application() {
    @Volatile
    var launched = false

    @Volatile
    var resumed = Resumed.None

    var started by mutableIntStateOf(0)

    var update: AppUpdate? = null

    val prefs: Prefs by lazy { Prefs.at(this) }

    val idle: IdleClock by lazy { IdleClock(SystemClock.uptimeMillis()) }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        Host.install(JvmSys)
    }

    override fun onCreate() {
        super.onCreate()
        SafeHome.install(this)
        if (SafeHome.main(packageName, SafeHome.process())) {
            Ink.scheme = if (Look.of(prefs.values.value).black) Scheme.Black else Scheme.Dark
            LockStart.watch(this)
        }
        Flavor.install(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SafeHome.player(packageName, SafeHome.process())) {
            Engines.onBuilt { CoverPush.start(this, it) }
        }
    }
}
