package net.seilent.funeplayer.client

import kotlinx.coroutines.flow.StateFlow

interface LyricFetch {
    val sources: StateFlow<List<Pair<String, Boolean>>>

    suspend fun setSource(id: String, on: Boolean)

    suspend fun moveSource(id: String, by: Int)
}
