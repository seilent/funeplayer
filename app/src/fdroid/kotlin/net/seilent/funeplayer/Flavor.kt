package net.seilent.funeplayer

import net.seilent.funeplayer.engine.Engines

object Flavor {
    fun install(app: FuneApp) {
        val process = SafeHome.process()
        if (SafeHome.main(app.packageName, process)) app.update = Updates(app, updateHttp(app))
        if (!SafeHome.player(app.packageName, process)) return
        Engines.second = lyricOffer()
        Engines.extensions = ::artExtensions
    }
}
