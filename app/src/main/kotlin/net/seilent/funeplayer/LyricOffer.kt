package net.seilent.funeplayer

import net.seilent.funekit.artist.Http
import net.seilent.funekit.artist.Lrclib
import net.seilent.funekit.artist.LyricStore
import net.seilent.funeplayer.engine.SecondLyrics
import net.seilent.funeplayer.netease.NeMix
import net.seilent.funeplayer.netease.NetEase
import java.io.File

fun lyricOffer(): (File, Http, String, () -> Boolean, (String) -> Unit) -> SecondLyrics = { dir, http, agent, on, log ->
    val n = NetEase(dir, http, agent, on, log = log)
    object : SecondLyrics {
        override val version: Int = NeMix.VERSION

        override fun get(q: Lrclib.Query, store: LyricStore): Lrclib.Found? = n.get(q, store)

        override fun sweep(): Boolean = n.sweep().errors == 0

        override fun marked(key: String): String? = n.marked(key)

        override fun unmark(keys: Collection<String>) = n.unmark(keys)
    }
}
