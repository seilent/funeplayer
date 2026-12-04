package net.seilent.funeplayer.ui

import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.PageId
import net.seilent.funekit.screens.music.PageModel
import net.seilent.funekit.screens.music.hub.HubState
import net.seilent.funekit.screens.music.hub.musicModel

fun pageModel(entry: Long, page: PageId, hub: HubState = HubState()): PageModel = when (page) {
    is MusicPage -> musicModel(entry, page, hub)
    else -> PageModel(entry, page)
}
