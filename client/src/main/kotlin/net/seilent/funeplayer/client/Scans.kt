package net.seilent.funeplayer.client

import kotlinx.coroutines.flow.StateFlow

interface Scans {
    val link: StateFlow<Long>

    suspend fun rescan(): Long

    suspend fun rebuild(): Long
}
