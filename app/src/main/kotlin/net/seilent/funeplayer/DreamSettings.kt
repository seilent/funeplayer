package net.seilent.funeplayer

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings

object DreamSettings {
    fun offered(context: Context): Boolean =
        context.packageManager.resolveActivity(Intent(Settings.ACTION_DREAM_SETTINGS), PackageManager.MATCH_DEFAULT_ONLY) != null

    fun open(context: Context) = context.open(Intent(Settings.ACTION_DREAM_SETTINGS))
}
