package net.seilent.funeplayer

import android.content.Context
import android.content.Intent
import net.seilent.funekit.artist.Http
import net.seilent.funeplayer.launcher.ui.LauncherSeam

val coreExtra: (Context, Intent) -> Unit = { _, _ -> }

internal fun launcherSeam(activity: MainActivity): LauncherSeam = LauncherSeam.Root

fun madeUp(context: Context): String? = null

fun useMadeUp(context: Context, choice: String) = Unit

fun updateHttp(context: Context): Http? = null
