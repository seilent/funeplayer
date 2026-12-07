package net.seilent.funeplayer

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Process
import net.seilent.funeplayer.engine.CoreFile
import net.seilent.funekit.fake.FakeSet
import net.seilent.funekit.fake.SetFile
import net.seilent.funekit.fake.read
import net.seilent.funekit.fake.write
import net.seilent.funeplayer.ui.settings.MADE_HUGE
import net.seilent.funeplayer.ui.settings.MADE_MAIN
import net.seilent.funeplayer.ui.settings.MADE_OFF

private const val PLAYER = ":player"
private const val CORE_EXTRA = "core"

val coreExtra: (Context, Intent) -> Unit = { context, intent ->
    val core = intent.getStringExtra(CORE_EXTRA)
    intent.removeExtra(CORE_EXTRA)
    if (core == CoreFile.FAKE || core == CoreFile.JNI) useCore(context, core)
}

fun madeUp(context: Context): String? = when {
    !CoreFile.fake(context.filesDir) -> MADE_OFF
    SetFile.read(context.filesDir) == FakeSet.Huge -> MADE_HUGE
    else -> MADE_MAIN
}

fun useMadeUp(context: Context, choice: String) {
    when (choice) {
        MADE_OFF -> CoreFile.write(context.filesDir, CoreFile.JNI)
        MADE_MAIN, MADE_HUGE -> {
            SetFile.write(context.filesDir, if (choice == MADE_HUGE) FakeSet.Huge else FakeSet.Main)
            CoreFile.write(context.filesDir, CoreFile.FAKE)
        }
        else -> return
    }
    killPlayer(context)
}

private fun useCore(context: Context, core: String) {
    CoreFile.write(context.filesDir, core)
    killPlayer(context)
}

private fun killPlayer(context: Context) {
    val pid = context.getSystemService(ActivityManager::class.java).runningAppProcesses?.firstOrNull { it.processName == context.packageName + PLAYER }?.pid ?: return
    Process.killProcess(pid)
}
