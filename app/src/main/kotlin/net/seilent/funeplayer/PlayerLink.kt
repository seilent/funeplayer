package net.seilent.funeplayer

import android.content.Context
import kotlinx.coroutines.Dispatchers
import net.seilent.funeplayer.client.FuneClient
import net.seilent.funekit.screens.host.ApiQuickplay
import net.seilent.funekit.screens.host.QpSource
import net.seilent.funekit.screens.music.MusicSource

object PlayerLink {
    @Volatile
    private var context: Context? = null

    private val client: FuneClient by lazy { FuneClient(checkNotNull(context), Dispatchers.IO).also { it.bind() } }

    private val music: MusicSource by lazy { client.let { MusicSource(it.library, it.player, it.quickplay, it.favorites, it.playlists, it.lyrics, it.settings, it.eq, it.scrobbling, it.modes, correction = it.correction) } }

    private val quickplay: QpSource by lazy { client.let { ApiQuickplay(it.library, it.player, it.quickplay) } }

    fun of(context: Context): FuneClient {
        if (this.context == null) this.context = context.applicationContext
        return client
    }

    fun music(context: Context): MusicSource {
        of(context)
        return music
    }

    fun quickplay(context: Context): QpSource {
        of(context)
        return quickplay
    }
}
