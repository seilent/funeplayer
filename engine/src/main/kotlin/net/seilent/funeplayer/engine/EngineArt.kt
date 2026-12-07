package net.seilent.funeplayer.engine

import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.api.Expired

object EngineArt {
    fun raw(engine: FuneEngine, generation: Long, ref: ArtRef, side: Int): ByteArray? = try {
        engine.art(generation, ref, side)?.let { ArtScale.read(it.adopt(), it.offset, it.length) }
    } catch (e: Expired) {
        null
    }
}
