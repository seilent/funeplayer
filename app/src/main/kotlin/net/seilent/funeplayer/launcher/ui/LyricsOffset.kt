package net.seilent.funeplayer.launcher.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.seilent.funekit.screens.host.TypedAsk
import net.seilent.funekit.screens.music.nowplaying.OffsetEdit
import net.seilent.funekit.screens.music.nowplaying.OffsetSheet
import net.seilent.funekit.screens.music.nowplaying.offsetAsk

private const val STEP_MS = 100
private const val COARSE_MS = 1000

class LyricsOffset(
    private val track: Long,
    start: Int,
    private val store: (Long, Int) -> Unit,
    private val typed: (TypedAsk) -> Boolean,
) : OffsetEdit {
    override var shownMs by mutableIntStateOf(start)
        private set
    override var editing by mutableStateOf(false)
        private set
    private var from = start

    override fun begin() {
        from = shownMs
        editing = true
    }

    override fun step(d: Int) = move(d * STEP_MS)

    override fun coarse(d: Int) = move(d * COARSE_MS)

    override fun keep() {
        editing = false
        if (shownMs == from) return
        from = shownMs
        store(track, shownMs)
    }

    override fun restore() {
        shownMs = from
        editing = false
    }

    override fun entry(adjust: Boolean) {
        typed(offsetAsk(shownMs, adjust, ::set))
    }

    override fun end() {}

    private fun set(ms: Int) {
        shownMs = ms
        from = ms
        store(track, ms)
    }

    private fun move(ms: Int) {
        if (editing) shownMs = (shownMs + ms).coerceIn(-OffsetSheet.MAX_MS, OffsetSheet.MAX_MS)
    }
}
