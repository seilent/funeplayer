package net.seilent.funeplayer.client

import kotlinx.coroutines.flow.StateFlow

interface LyricFetch {
    val online: StateFlow<Long>

    val sources: StateFlow<List<Pair<String, Boolean>>>

    suspend fun phoneLyrics(title: String, artist: String, durationMs: Long): Pair<String, String>?

    suspend fun setSource(id: String, on: Boolean)

    suspend fun moveSource(id: String, by: Int)
}
