package net.seilent.funeplayer

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri

fun Context.donate(): Boolean = open(Intent(Intent.ACTION_VIEW, "https://ko-fi.com/seilent".toUri()))
