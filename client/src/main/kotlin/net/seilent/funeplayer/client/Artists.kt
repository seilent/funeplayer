package net.seilent.funeplayer.client

import kotlinx.coroutines.flow.StateFlow

interface Artists {
    val byAlbum: StateFlow<Boolean>

    suspend fun setByAlbum(byAlbum: Boolean)
}
