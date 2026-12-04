package net.seilent.funeplayer.launcher.ui

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.screens.eq.EqId
import net.seilent.funekit.screens.host.musicSaved
import net.seilent.funekit.screens.host.savedMusic
import net.seilent.funekit.screens.music.Anchor
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.PageModels
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funekit.screens.music.lists.ListViewModel

class SavedPage(val screen: Screen, val pivot: Int = 0, val anchor: Anchor? = null, val state: List<Any>? = null)

class SavedStack(val entries: Long, val pages: List<SavedPage>)

class StackKeep(val restored: SavedStack?) {
    var save: () -> SavedStack = { restored ?: SavedStack(0L, emptyList()) }
}

private fun savedOf(p: SavedPage): ArrayList<Any>? = when (val s = p.screen) {
    Screen.Drawer -> arrayListOf("drawer")
    is Screen.Music -> savedMusic(s.music, p.pivot, p.anchor, p.state)
    is Screen.Settings -> arrayListOf("settings", s.entry, p.pivot, ArrayList(p.state.orEmpty()))
    is Screen.Eq -> arrayListOf("eq", s.entry, p.pivot, ArrayList(p.state.orEmpty()), s.page.header)
    is Screen.Rescan, is Screen.ArtBrowse, is Screen.ArtPick -> null
}

private fun savedFrom(v: List<*>): SavedPage? = musicSaved(v)?.let { SavedPage(Screen.Music(it.entry), it.pivot, it.anchor, it.state) } ?: when (v.firstOrNull()) {
    "drawer" -> SavedPage(Screen.Drawer)
    "settings" -> {
        val (_, entry, pivot, state) = v
        if (entry is Long && pivot is Int && state is List<*>) SavedPage(Screen.Settings(entry), pivot, null, state.filterNotNull()) else null
    }
    "eq" -> {
        val (_, entry, pivot, state) = v
        val header = v.last() as? String
        if (entry is Long && pivot is Int && state is List<*>) SavedPage(header?.let { Screen.Eq(entry, EqId(it)) } ?: Screen.Eq(entry), pivot, null, state.filterNotNull()) else null
    }
    else -> null
}

val StackSaver: Saver<StackKeep, Any> = listSaver(
    save = { k ->
        val s = k.save()
        listOf<Any>(s.entries) + s.pages.mapNotNull(::savedOf)
    },
    restore = { v ->
        (v.firstOrNull() as? Long)?.let { entries -> StackKeep(SavedStack(entries, v.drop(1).mapNotNull { (it as? List<*>)?.let(::savedFrom) })) }
    },
)

fun savedStack(stack: PageStack<Screen>, models: PageModels): SavedStack = SavedStack(
    stack.entries,
    stack.pages.map { s ->
        val m = (s as? Screen.Paged)?.let { models[it.entry] }
        SavedPage(s, m?.pivot ?: 0, m?.anchor, m?.state())
    },
)

fun restoredSearch(stack: PageStack<Screen>, models: PageModels): String? = stack.pages.asReversed().firstNotNullOfOrNull { sc ->
    (sc as? Screen.Music)?.takeIf { it.page is MusicPage.Search }?.let { (models[it.entry] as? HubModel)?.committed() }
}?.takeIf { it.isNotEmpty() }

fun restoreStack(stack: PageStack<Screen>, saved: SavedStack?, models: PageModels, drawer: () -> Unit) {
    models.retain(saved?.pages.orEmpty().mapNotNullTo(HashSet()) { (it.screen as? Screen.Paged)?.entry })
    if (saved == null) return
    stack.entries = saved.entries
    for (p in saved.pages) {
        val s = p.screen
        if (s is Screen.Paged) models.restore(s.entry, s.page, p.pivot, p.anchor, p.state)
        if (s is Screen.Music) (models[s.entry] as? ListViewModel)?.let { if (it.head == null) it.head = s.music.head }
        if (s == Screen.Drawer) drawer()
        stack.pages.add(s)
    }
}
