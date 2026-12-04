package net.seilent.funeplayer.widget

import android.appwidget.AppWidgetManager
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.Display
import kotlin.math.roundToInt

object CoverSize {
    private const val TRUSTED = 128
    private const val DECORATIONS = 64

    fun dp(sizes: List<Pair<Float, Float>>?, minWidth: Int, maxHeight: Int): Pair<Float, Float> =
        sizes?.firstOrNull() ?: (minWidth.toFloat() to maxHeight.toFloat())

    @Suppress("DEPRECATION")
    fun dp(options: Bundle): Pair<Float, Float> {
        val sizes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            options.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)?.map { it.width to it.height }
        } else {
            null
        }
        return dp(sizes, options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH), options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT))
    }

    fun px(dp: Pair<Float, Float>, density: Float): Pair<Int, Int>? =
        ((dp.first * density).roundToInt() to (dp.second * density).roundToInt()).takeIf { it.first > 0 && it.second > 0 }

    fun isCover(id: Int, flags: Int): Boolean =
        id != Display.DEFAULT_DISPLAY && flags and Display.FLAG_PRESENTATION != 0 && flags and TRUSTED != 0 && flags and DECORATIONS != 0

    fun isCover(display: Display): Boolean = isCover(display.displayId, display.flags)

    fun cover(displays: List<Pair<Int, Int>>): Int = displays.firstOrNull { (id, f) -> isCover(id, f) }?.first ?: Display.DEFAULT_DISPLAY
}
