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
import net.seilent.funekit.kit.textWidth
import net.seilent.funeplayer.launcher.AppRow
import net.seilent.funekit.screens.host.playlistsSub

private const val NEWEST = 3

const val NO_APPS = "no apps"

enum class HomeKey(override val word: String, override val sub: String) : HomeEntry {
    Music("music", "albums artists playlists songs genres"),
    Playlists("playlists", "now playing saved"),
    History("history", "recent new"),
    Apps("apps", NO_APPS),
    Settings("settings", "output library display power"),
    Retry("retry", "safe home"),
    ;

    override val ring: Boolean get() = this == Music
}

fun homeKeys(safe: Boolean, cover: Boolean = false): List<HomeKey> = when {
    cover -> listOf(HomeKey.Music, HomeKey.Playlists, HomeKey.History)
    else -> listOf(HomeKey.Music, HomeKey.Playlists, HomeKey.History, HomeKey.Apps, HomeKey.Settings) + if (safe) listOf(HomeKey.Retry) else emptyList()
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

fun appsNames(rows: List<AppRow>, self: String): List<String> =
    rows.filter { it.app.pkg != self }.distinctBy { it.app.user to it.app.pkg }.sortedByDescending { it.app.installed }
        .map { it.app.label }.distinctBy { asciiLower(it) }

private fun asciiLower(n: String): String = buildString { for (c in n) append(if (c in 'A'..'Z') c.lowercaseChar() else c) }

fun appsSubMax64(s: Scale): Int = pen64(Tok.canvasW, s.stdPpu) - pen64(Tok.homeTextX + Tok.homeSubtitleX, s.stdPpu)

fun homeSub(apps: String, lists: Int? = 0): (HomeEntry) -> String = {
    when (it) {
        HomeKey.Apps -> apps
        HomeKey.Playlists -> lists?.let { n -> playlistsSub(n, HomeKey.Playlists) } ?: ""
        else -> it.sub
    }
}

fun subWidth64(m: TextMeasurer, fonts: FontFamily.Resolver, s: Scale, density: Density): (String) -> Int {
    val w = textWidth(Roles.homeSubtitle, roleStyle(Roles.homeSubtitle, s, density, Ink.white, ppu = s.stdPpu), fonts, density, null, s.board.fontHanMinPx)
    return { pen64(w(it)) }
}
