package net.seilent.funeplayer.engine

import android.os.SystemClock
import net.seilent.funekit.artist.LyricSources
import net.seilent.funekit.artist.Sweep

class LyricBreakers(clock: () -> Long = SystemClock::elapsedRealtime) {
    private val breakers = LyricSources.ORDER.associateWith { Sweep.Breaker(clock, TRIP, PAUSE_MS) }

    fun open(id: String): Boolean = breakers.getValue(id).open

    fun result(id: String, failed: Boolean) = breakers.getValue(id).result(failed)

    fun network() = breakers.values.forEach { it.network() }

    companion object {
        const val TRIP = 3
        const val PAUSE_MS = 15L * 60 * 1000
    }
}
