package net.seilent.funeplayer.ui.music

import net.seilent.funekit.api.Settings
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.screens.host.VolumeLevel
import kotlin.math.roundToInt

private const val PCT = 100

interface StreamVolume {
    fun index(): Int
    fun max(): Int
    fun set(index: Int, flags: Int)
}

class VolumeSource(private val settings: Settings?, private val stream: StreamVolume) : VolumeLevel {
    val owned: Boolean
        get() = settings?.sound?.value?.volumePct != null

    override fun percent(): Int {
        if (owned) return settings?.sound?.value?.volumePct ?: 0
        val max = stream.max()
        if (max <= 0) return 0
        return (PCT * stream.index().coerceIn(0, max).toFloat() / max).roundToInt()
    }

    override fun stepPct(): Int {
        if (owned) return settings?.sound?.value?.volumeStepPct ?: 1
        val max = stream.max()
        return if (max <= 0) PCT else (PCT * indexes(max) + max - 1) / max
    }

    override fun maxPct(): Int? {
        if (owned) return settings?.sound?.value?.maxVolume
        val max = stream.max()
        if (max <= 0) return null
        return (PCT * cap(max).toFloat() / max).roundToInt()
    }

    override suspend fun step(detents: Int) {
        val s = settings
        if (owned && s != null) {
            s.stepVolume(detents)
            return
        }
        val max = stream.max()
        if (max <= 0) return
        try {
            stream.set((stream.index() + detents * indexes(max)).coerceIn(0, maxOf(stream.index(), cap(max))), 0)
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
            stream.set((pct.coerceIn(0, PCT) * max.toFloat() / PCT).roundToInt().coerceAtMost(cap(max)), 0)
        } catch (_: SecurityException) {
        }
    }

    private fun indexes(max: Int): Int = maxOf(1, ((settings?.sound?.value?.volumeStep ?: Tok.volume_stepDefault.toInt()) * max.toFloat() / PCT).roundToInt())

    private fun cap(max: Int): Int = (settings?.sound?.value?.maxVolume ?: PCT) * max / PCT
}
