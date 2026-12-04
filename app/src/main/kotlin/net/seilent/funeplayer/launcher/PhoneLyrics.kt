package net.seilent.funeplayer.launcher

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.core.Lrc
import net.seilent.funekit.screens.host.TypedAsk
import net.seilent.funekit.screens.music.nowplaying.OffsetEdit
import net.seilent.funekit.screens.music.nowplaying.PhoneLyrics as NpPhoneLyrics
import net.seilent.funekit.screens.music.nowplaying.PhoneTrack
import net.seilent.funeplayer.client.LyricFetch
import net.seilent.funeplayer.launcher.ui.LyricsOffset
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32

data class PhoneKey(val title: String, val artist: String) {
    companion object {
        fun of(t: PhoneTrack?): PhoneKey? {
            if (t == null || t.title.isBlank() || t.artist.isBlank()) return null
            return PhoneKey(t.title, t.artist)
        }
    }
}

class PhoneLyrics(
    private val run: (() -> Unit) -> Boolean,
    private val chain: (Ask) -> Found,
    private val poke: () -> Unit,
    private val log: (String) -> Unit = {},
) {
    data class Ask(val key: PhoneKey, val durationMs: Long)

    sealed interface Found {
        data class Copy(val text: String, val source: String) : Found
        data object Miss : Found
        data object Unavailable : Found
    }

    enum class Kind { Pending, Copy, Miss, Unavailable }

    data class Entry(
        val kind: Kind,
        val copy: Lrc.Parsed? = null,
        val crc: Long? = null,
        val source: String? = null,
        val askedMs: Long = 0,
        val reasks: Int = 0,
    ) {
        val has: Boolean get() = kind == Kind.Copy

        val follow: Boolean? get() = when (kind) {
            Kind.Pending -> null
            Kind.Copy -> copy?.have == Lrc.Have.Synced
            else -> false
        }
    }

    private val lock = Any()
    private val entries = lru<PhoneKey, Entry>(COPIES)
    private val offsets = lru<PhoneKey, Int>(OFFSETS)
    private var seen: PhoneKey? = null
    private var seenAt = 0L
    private var queued: Ask? = null
    private var posted = false
    private var gen = 0

    private val _mode = MutableStateFlow(false)
    val modes: StateFlow<Boolean> = _mode.asStateFlow()
    var mode: Boolean
        get() = _mode.value
        set(on) {
            _mode.value = on
        }
    var settled: PhoneKey? = null
        get() = synchronized(lock) { field }
        private set

    fun entry(key: PhoneKey): Entry? = synchronized(lock) { entries[key] }

    fun offset(key: PhoneKey): Int = synchronized(lock) { offsets[key] ?: 0 }

    fun offset(key: PhoneKey, ms: Int) = synchronized(lock) {
        if (ms == 0) offsets.remove(key) else offsets[key] = ms
    }

    fun see(track: PhoneTrack?, now: Long, shown: Boolean): Long? = synchronized(lock) {
        val key = PhoneKey.of(track)
        if (track == null || key == null) {
            seen = null
            settled = null
            return null
        }
        if (key != seen) {
            seen = key
            seenAt = now
        }
        val wait = SETTLE_MS - (now - seenAt)
        if (wait > 0) return wait
        if (settled != key) {
            settled = key
            if (entries[key]?.kind == Kind.Unavailable) entries.remove(key)
        }
        if (shown) want(Ask(key, track.durationMs))
        return null
    }

    private fun want(a: Ask) {
        val e = entries[a.key]
        val again = e != null && e.kind == Kind.Miss && a.durationMs > 0 && a.durationMs != e.askedMs && e.reasks < REASKS
        if (e != null && !again) return
        queued?.let { entries.remove(it.key) }
        entries[a.key] = Entry(Kind.Pending, askedMs = a.durationMs, reasks = if (e == null) 0 else e.reasks + 1)
        queued = a
        if (posted) return
        posted = true
        if (!run { work() }) {
            posted = false
            queued = null
            entries[a.key] = Entry(Kind.Unavailable)
        }
    }

    private fun work() {
        val (a, g) = synchronized(lock) {
            posted = false
            (queued ?: return).also { queued = null } to gen
        }
        val got = try {
            chain(a)
        } catch (t: Throwable) {
            if (t is VirtualMachineError) throw t
            log("phone lyrics ${a.key.title}: $t")
            Found.Unavailable
        }
        val kept = synchronized(lock) {
            val prev = entries[a.key]
            if (g != gen) {
                if (prev?.kind == Kind.Pending && queued?.key != a.key) entries.remove(a.key)
                return@synchronized false
            }
            entries[a.key] = when (got) {
                is Found.Copy -> stored(got, a, prev)
                Found.Miss -> Entry(Kind.Miss, askedMs = a.durationMs, reasks = prev?.reasks ?: 0)
                Found.Unavailable -> Entry(Kind.Unavailable)
            }
            true
        }
        log("phone lyrics ${a.key.title} -> ${if (kept) entry(a.key)?.kind?.name?.lowercase() else "dropped"}")
        poke()
    }

    private fun stored(got: Found.Copy, a: Ask, prev: Entry?): Entry {
        val body = got.text.toByteArray(Charsets.UTF_8)
        val parsed = Lrc.parse(body)
        if (parsed.have == Lrc.Have.None) return Entry(Kind.Miss, askedMs = a.durationMs, reasks = prev?.reasks ?: 0)
        return Entry(Kind.Copy, parsed, CRC32().apply { update(body) }.value, got.source, a.durationMs, prev?.reasks ?: 0)
    }

    fun retry() {
        synchronized(lock) { entries.values.removeAll { it.kind == Kind.Unavailable } }
        poke()
    }

    fun sources(off: String?) {
        synchronized(lock) {
            gen++
            entries.values.removeAll { it.kind == Kind.Miss || it.kind == Kind.Unavailable || (it.kind == Kind.Copy && it.source == off) }
        }
        poke()
    }

    companion object {
        const val SETTLE_MS = 1500L
        const val COPIES = 16
        const val OFFSETS = 64
        const val REASKS = 2

        private fun <K, V> lru(cap: Int) = object : LinkedHashMap<K, V>(cap, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>) = size > cap
        }
    }
}

class KitPhoneLyrics(
    private val phone: PhoneLyrics,
    private val track: () -> PhoneTrack?,
    private val shown: StateFlow<Boolean>,
    private val typed: (TypedAsk) -> Boolean,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val exec: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { Thread(it, "phonelyrics").apply { isDaemon = true } },
) : NpPhoneLyrics {
    private data class Shown(val key: PhoneKey, val kind: PhoneLyrics.Kind?, val crc: Long?, val offset: Int)

    private val _revision = MutableStateFlow(0L)
    override val mode: StateFlow<Boolean> = phone.modes
    override val revision: StateFlow<Long> = _revision.asStateFlow()
    private var settle: ScheduledFuture<*>? = null
    private var show: Shown? = null

    override fun setMode(on: Boolean) {
        phone.mode = on
    }

    fun poke() {
        live { exec.execute { pump() } }
    }

    fun shutdown() = exec.shutdownNow()

    private fun pump() {
        phone.see(track(), clock(), shown.value)?.let { wait ->
            settle?.cancel(false)
            settle = live { exec.schedule({ pump() }, wait, TimeUnit.MILLISECONDS) }
        }
        val now = key()?.let { k -> phone.entry(k).let { Shown(k, it?.kind, it?.crc, phone.offset(k)) } }
        if (now == show) return
        show = now
        _revision.value++
    }

    private fun key(): PhoneKey? = phone.settled?.takeIf { it == PhoneKey.of(track()) }

    private fun keyOf(t: PhoneTrack): PhoneKey? = key()?.takeIf { it.title == t.title && it.artist == t.artist }

    override suspend fun lyrics(t: PhoneTrack): String? {
        val key = keyOf(t) ?: return null
        val p = phone.entry(key)?.takeIf { it.has }?.copy ?: return null
        return if (p.have == Lrc.Have.Synced) text(p.lines) else p.plain.joinToString("\n") { Lrc.cut(it) }
    }

    override fun offsetMs(t: PhoneTrack): Int = keyOf(t)?.let { phone.offset(it) } ?: 0

    override fun offset(t: PhoneTrack): OffsetEdit? = keyOf(t)?.let { k ->
        LyricsOffset(0, phone.offset(k), { _, ms ->
            phone.offset(k, ms)
            poke()
        }, typed)
    }

    private companion object {
        const val SECOND = 1000L
        const val MINUTE = 60_000L

        fun text(lines: List<Lrc.Line>): String =
            lines.joinToString("\n") { l -> "[%02d:%02d.%02d]%s".format(l.ms / MINUTE, l.ms / SECOND % 60, l.ms % SECOND / 10, Lrc.cut(l.text)) }
    }
}

class PhoneFetch(
    private val fetch: LyricFetch,
    track: () -> PhoneTrack?,
    shown: StateFlow<Boolean>,
    typed: (TypedAsk) -> Boolean,
    log: (String) -> Unit,
) {
    private val exec = Executors.newSingleThreadExecutor { Thread(it, "phonefetch").apply { isDaemon = true } }
    val phone: PhoneLyrics = PhoneLyrics(::post, ::ask, { kit.poke() }, log)
    val kit: KitPhoneLyrics = KitPhoneLyrics(phone, track, shown, typed)

    private fun post(task: () -> Unit): Boolean = live { exec.execute(task) } != null

    private fun ask(a: PhoneLyrics.Ask): PhoneLyrics.Found {
        val got = runBlocking { fetch.phoneLyrics(a.key.title, a.key.artist, a.durationMs) } ?: return PhoneLyrics.Found.Miss
        return PhoneLyrics.Found.Copy(got.first, got.second)
    }

    fun shutdown() {
        exec.shutdownNow()
        kit.shutdown()
    }
}

private inline fun <T> live(block: () -> T): T? = try {
    block()
} catch (_: RejectedExecutionException) {
    null
}
