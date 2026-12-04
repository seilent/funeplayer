package net.seilent.funeplayer.ui.music

import android.media.AudioManager
import net.seilent.funekit.api.Settings
import net.seilent.funekit.api.engine.Output
import net.seilent.funekit.screens.host.VolumeLevel
import kotlin.math.abs
import kotlin.math.roundToInt

private const val PCT = 100

interface StreamVolume {
    fun index(): Int
    fun max(): Int
    fun adjust(direction: Int, flags: Int)
    fun set(index: Int, flags: Int)
}

class VolumeSource(private val settings: Settings?, private val stream: StreamVolume) : VolumeLevel {
    val owned: Boolean
        get() = settings?.sound?.value?.let { it.output == Output.Usb && it.volumePct != null } == true

    override fun percent(): Int {
        if (owned) return settings?.sound?.value?.volumePct ?: 0
        val max = stream.max()
        if (max <= 0) return 0
        return (PCT * stream.index().coerceIn(0, max).toFloat() / max).roundToInt()
    }

    override fun stepPct(): Int {
        if (owned) return settings?.sound?.value?.volumeStepPct ?: 1
        val max = stream.max()
        return if (max <= 0) PCT else (PCT + max - 1) / max
    }

    override suspend fun step(detents: Int) {
        val s = settings
        if (owned && s != null) {
            s.stepVolume(detents)
            return
        }
        val dir = if (detents > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        try {
            repeat(abs(detents)) { stream.adjust(dir, 0) }
        } catch (_: SecurityException) {
        }
    }

    override suspend fun set(pct: Int) {
        val s = settings
        if (owned && s != null) {
            s.setVolumePercent(pct.coerceIn(0, PCT))
            return
        }
        val max = stream.max()
        if (max <= 0) return
        try {
            stream.set((pct.coerceIn(0, PCT) * max.toFloat() / PCT).roundToInt(), 0)
        } catch (_: SecurityException) {
        }
    }
}
