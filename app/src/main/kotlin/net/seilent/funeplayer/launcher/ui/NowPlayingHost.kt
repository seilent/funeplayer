package net.seilent.funeplayer.launcher.ui

import android.content.Context
import android.content.pm.PackageManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.flowWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import net.seilent.funeplayer.nowplaying.NowPlaying
import net.seilent.funeplayer.nowplaying.Playing
import net.seilent.funekit.screens.host.PhoneSession
import net.seilent.funekit.screens.music.nowplaying.PhoneRepeat
import net.seilent.funekit.screens.music.nowplaying.PhoneTrack

fun appLabel(context: Context, pkg: String): String = try {
    val pm = context.packageManager
    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
} catch (e: PackageManager.NameNotFoundException) {
    pkg
}

fun phoneTrack(p: Playing, label: String): PhoneTrack = PhoneTrack(
    label,
    p.title ?: "",
    p.artist ?: "",
    p.album ?: "",
    p.playing,
    !p.playing && p.title != null,
    p.duration,
    maxOf(0L, p.position),
    p.anchor,
    p.speed,
    false,
    PhoneRepeat.Off,
    0,
    0,
    p.art?.bitmap,
)

fun phoneOf(sessions: List<Playing>, own: String): Playing? {
    val others = sessions.filter { it.pkg != own }
    return others.firstOrNull { it.title != null && it.playing } ?: others.firstOrNull { it.title != null }
}

fun phoneSessions(context: Context, lifecycle: Lifecycle, scope: CoroutineScope): StateFlow<PhoneSession?> {
    var label: Pair<String, String>? = null
    fun session(p: Playing): PhoneSession {
        val l = label?.takeIf { it.first == p.pkg }?.second ?: appLabel(context, p.pkg).also { label = p.pkg to it }
        return PhoneSession(phoneTrack(p, l), { NowPlaying.toggle(p) }) { d -> if (d > 0) NowPlaying.next(p) else NowPlaying.previous(p) }
    }
    return NowPlaying.sessions.flowWithLifecycle(lifecycle, Lifecycle.State.STARTED).map { s -> phoneOf(s, context.packageName)?.let(::session) }
        .stateIn(scope, SharingStarted.Eagerly, phoneOf(NowPlaying.sessions.value, context.packageName)?.let(::session))
}
