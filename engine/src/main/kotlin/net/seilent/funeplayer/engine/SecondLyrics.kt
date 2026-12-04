package net.seilent.funeplayer.engine

import net.seilent.funekit.artist.Lrclib
import net.seilent.funekit.artist.LyricSources
import net.seilent.funekit.artist.LyricStore

interface SecondLyrics {
    val version: Int

    fun get(q: Lrclib.Query, store: LyricStore): Lrclib.Found?

    fun sweep(): Boolean

    fun marked(key: String): String?

    fun unmark(keys: Collection<String>)
}

class SourceChoice(start: LyricSources, private val keep: (LyricSources) -> Unit) {
    @Volatile
    var now = start
        private set

    fun set(id: String, on: Boolean) = update(if (id == LyricSources.LRCLIB) now.copy(lrclib = on) else now.copy(netease = on))

    fun move(id: String, by: Int) = update(now.moved(id, by))

    private fun update(s: LyricSources) {
        now = s
        keep(s)
    }
}
