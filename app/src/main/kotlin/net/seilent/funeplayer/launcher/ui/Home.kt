package net.seilent.funeplayer.launcher.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import net.seilent.funekit.Roles
import net.seilent.funekit.Scale
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.home.HomeEntry
import net.seilent.funekit.kit.pen64
import net.seilent.funekit.kit.roleStyle
import net.seilent.funekit.kit.cased
import net.seilent.funekit.kit.textWidth
import net.seilent.funekit.screens.music.overlay.NAME_NOT_ALLOWED
import net.seilent.funekit.screens.music.overlay.NAME_TAKEN
import net.seilent.funeplayer.launcher.AppHome
import net.seilent.funeplayer.launcher.AppRow
import net.seilent.funekit.screens.host.playlistsSub

private const val NEWEST = 3

const val NO_APPS = "no apps"
const val NAME_TOO_LONG = "name too long"

enum class HomeKey(override val word: String, override val sub: String) : HomeEntry {
    Music("music", "albums artists playlists songs genres"),
    Books("books", ""),
    Playlists("playlists", "now playing saved"),
    History("history", "recent new"),
    Apps("apps", NO_APPS),
    Settings("settings", "output library display power"),
    Retry("retry", "safe home"),
    ;

    override val ring: Boolean get() = this == Music
}

fun homeKeys(safe: Boolean, cover: Boolean = false, books: Boolean = false): List<HomeKey> = when {
    cover -> listOf(HomeKey.Music, HomeKey.Playlists, HomeKey.History)
    else -> listOf(HomeKey.Music) + (if (books) listOf(HomeKey.Books) else emptyList()) +
        listOf(HomeKey.Playlists, HomeKey.History, HomeKey.Apps, HomeKey.Settings) + if (safe) listOf(HomeKey.Retry) else emptyList()
}

fun booksSub(n: Int): String = "$n " + if (n == 1) "book" else "books"

fun homeList(keys: List<HomeKey>, apps: List<AppHome>, log: (String) -> Unit): List<HomeEntry> {
    val seen = keys.map { cased(it.word, Roles.homeItem) }.toMutableSet()
    val out = ArrayList<HomeEntry>(keys.filter { it != HomeKey.Retry })
    for (a in apps) if (seen.add(cased(a.word, Roles.homeItem))) out += a else log("home entry: ${a.app.key} word taken")
    if (HomeKey.Retry in keys) out += HomeKey.Retry
    return out
}

fun homeRefusal(text: String, others: List<String>, fits: (String) -> Boolean): String? {
    val form = cased(text, Roles.homeItem)
    val taken = HomeKey.entries.any { cased(it.word, Roles.homeItem) == form } || others.any { cased(it, Roles.homeItem) == form }
    return when {
        text.isEmpty() -> NAME_NOT_ALLOWED
        taken -> NAME_TAKEN
        !fits(text) -> NAME_TOO_LONG
        else -> null
    }
}

fun homeItemMax64(s: Scale): Int = pen64(s.canvasW, s.stdPpu) - pen64(s.homeLay.textX, s.stdPpu)

fun itemWidth64(fonts: FontFamily.Resolver, s: Scale, density: Density): (String) -> Int {
    val w = textWidth(Roles.homeItem, roleStyle(Roles.homeItem, s, density, Ink.white, ppu = s.stdPpu), fonts, density, null, s.board.fontHanMinPx)
    return { pen64(w(it)) }
}

fun appsSub(names: List<String>, max64: Int, width64: (String) -> Int): String {
    var out = ""
    for (n in names.take(NEWEST)) {
        val l = asciiLower(n)
        val more = if (out.isEmpty()) l else "$out $l"
        if (out.isNotEmpty() && width64(more) > max64) break
        out = more
    }
    return out.ifEmpty { NO_APPS }
}

fun subWords(name: String, max64: Int, width64: (String) -> Int): String {
    var out = ""
    for (w in name.split(' ').filter { it.isNotEmpty() }) {
        val more = if (out.isEmpty()) w else "$out $w"
        if (width64(more) > max64) break
        out = more
    }
    return out
}

fun appsNames(rows: List<AppRow>, self: String): List<String> =
    rows.filter { it.app.pkg != self }.distinctBy { it.app.user to it.app.pkg }.sortedByDescending { it.app.installed }
        .map { it.app.name }.distinctBy { asciiLower(it) }

private fun asciiLower(n: String): String = buildString { for (c in n) append(if (c in 'A'..'Z') c.lowercaseChar() else c) }

fun appsSubMax64(s: Scale): Int = pen64(s.canvasW, s.stdPpu) - pen64(s.homeLay.textX + Tok.homeSubtitleX, s.stdPpu)

fun homeSub(apps: String, lists: Int? = 0, books: Int? = 0, fit: (String) -> String = { it }): (HomeEntry) -> String = {
    when (it) {
        HomeKey.Apps -> apps
        HomeKey.Playlists -> lists?.let { n -> playlistsSub(n, HomeKey.Playlists) } ?: ""
        HomeKey.Books -> books?.let(::booksSub) ?: ""
        is AppHome -> fit(it.sub)
        else -> it.sub
    }
}

fun subWidth64(m: TextMeasurer, fonts: FontFamily.Resolver, s: Scale, density: Density): (String) -> Int {
    val w = textWidth(Roles.homeSubtitle, roleStyle(Roles.homeSubtitle, s, density, Ink.white, ppu = s.stdPpu), fonts, density, null, s.board.fontHanMinPx)
    return { pen64(w(it)) }
}
