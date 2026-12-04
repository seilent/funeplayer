package net.seilent.funeplayer

import net.seilent.funeplayer.engine.Engines

object Flavor {
    fun install(app: FuneApp) {
        if (!SafeHome.player(app.packageName, SafeHome.process())) return
        Engines.second = lyricOffer()
        Engines.extensions = ::artExtensions
    }
}
