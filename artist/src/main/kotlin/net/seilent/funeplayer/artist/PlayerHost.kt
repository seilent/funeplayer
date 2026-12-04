package net.seilent.funeplayer.artist

import net.seilent.funekit.artist.Agent
import net.seilent.funekit.artist.Sources
import net.seilent.funekit.artist.Wikimedia

object PlayerHost {
    val ORDER = listOf(Sources.FANART_TV, Wikimedia.SOURCE, Sources.DEEZER)

    val SOURCES = Sources(theAudioDb = false, discogs = false, fanartTv = false, deezer = true, commons = true, order = ORDER)

    fun ids(extensions: List<String>): List<String> = ORDER.flatMap { if (it == Sources.FANART_TV) listOf(it) + extensions else listOf(it) }

    fun order(stored: String?, ids: List<String> = ORDER): List<String> {
        val out = Sources.order(stored, emptyList()).filter { it in ids }.toMutableList()
        for ((i, id) in ids.withIndex()) {
            if (id in out) continue
            val before = ids.subList(0, i).lastOrNull { it in out }
            if (before == null) out += id else out.add(out.indexOf(before) + 1, id)
        }
        return out
    }

    fun sources(on: Set<String>, order: List<String>, key: String, ext: List<String> = emptyList()): Sources {
        fun of(id: String) = id in on
        return Sources(
            theAudioDb = false, discogs = false, fanartTv = of(Sources.FANART_TV), fanartTvKey = key,
            deezer = of(Sources.DEEZER), order = order, commons = of(Wikimedia.SOURCE), plugins = ext.associateWith { it in on },
        )
    }

    fun agent(version: String) = Agent(
        "$NAME/$version (https://github.com/seilent/funeplayer)",
        "$NAME/$version (https://github.com/seilent/funeplayer)",
        NAME,
        NAME,
        version,
    )

    private const val NAME = "funeplayer"
}
