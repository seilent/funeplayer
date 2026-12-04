package net.seilent.funeplayer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.view.Display
import net.seilent.funeplayer.launcher.Prefs
import net.seilent.funeplayer.ui.settings.Look
import net.seilent.funeplayer.widget.CoverLaunch

object LockStart {
    private const val FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or
        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or Intent.FLAG_ACTIVITY_NO_USER_ACTION

    fun watch(context: Context) {
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = screenOff(c.applicationContext)
        }
        val f = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) context.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED) else context.registerReceiver(r, f)
    }

    fun screenOff(context: Context) {
        val d by lazy { context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY) }
        val size by lazy { realSize(d) }
        val skip = when {
            !Look.of(Prefs.of(context).values.value).lock -> "off"
            context.getSystemService(PowerManager::class.java).isInteractive -> "awake at off"
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !HomeRole.held(context) -> "not home"
            context.getSystemService(AudioManager::class.java)?.mode != AudioManager.MODE_NORMAL -> "in a call"
            size.y < size.x -> "landscape"
            SafeHome.safe(context) -> "safe"
            else -> null
        }
        if (skip != null) {
            lockLog("lock: $skip")
            return
        }
        context.startActivity(Intent(context, LockActivity::class.java).addFlags(FLAGS), CoverLaunch.options(Display.DEFAULT_DISPLAY).toBundle())
        lockLog("lock: start ${d.rotation} ${size.x}x${size.y}")
    }

    @Suppress("DEPRECATION")
    private fun realSize(d: Display): Point = Point().also { d.getRealSize(it) }
}
