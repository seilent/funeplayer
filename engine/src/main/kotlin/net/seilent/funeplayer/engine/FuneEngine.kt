package net.seilent.funeplayer.engine

import android.os.Binder
import android.os.CancellationSignal
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.api.EngineEvent
import net.seilent.funekit.api.Expired
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.api.Repeat
import net.seilent.funekit.api.TrackSet
import net.seilent.funekit.api.engine.Sound
import net.seilent.funeplayer.wire.Answer
import net.seilent.funeplayer.wire.Call
import net.seilent.funeplayer.wire.CallP
import net.seilent.funeplayer.wire.EventP
import net.seilent.funeplayer.wire.Fault
import net.seilent.funeplayer.wire.IFune
import net.seilent.funeplayer.wire.IFuneListener
import net.seilent.funeplayer.wire.Item
import net.seilent.funeplayer.wire.ItemP
import net.seilent.funeplayer.wire.Query
import net.seilent.funeplayer.wire.Reply
import net.seilent.funeplayer.wire.ReplyP
import net.seilent.funeplayer.wire.StateP
import net.seilent.funeplayer.wire.live
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KClass

class FuneEngine(
    private val native: Native,
    private val scope: CoroutineScope,
    val clock: () -> Long,
    private val command: CoroutineDispatcher,
    private val publish: CoroutineDispatcher,
    leaseMs: Long,
    private val start: Long,
    private val boot: String? = null,
    private val sleepStore: SyncedFile? = null,
    private val wait: suspend (Long) -> Unit = { delay(it) },
    val log: (String) -> Unit = {},
) {
    private sealed interface Asker

    private class Peer(val to: IBinder, val id: Long) : Asker

    private class Own(val reply: CompletableDeferred<Reply>) : Asker

    private sealed interface Work

    private class Cmd(val asker: Asker, val call: Call) : Work

    private data object Due : Work

    private sealed interface Push

    private class Attached(val seq: Long) : Push

    private class Replied(val id: Long, val reply: Reply) : Push

    private class Stated(val state: PlayerState) : Push

    private class Evented(val seq: Long, val event: EngineEvent) : Push

    private class Changed(val item: Item) : Push

    private data class EventKey(val seq: Long)

    private data class ReplyKey(val id: Long)

    private inner class Entry(val listener: IFuneListener) : IBinder.DeathRecipient {
        val binder: IBinder = listener.asBinder()
        val pending = LinkedHashMap<Any, Push>()
        var seq = 0L
        var events = 0
        var waiting = false

        override fun binderDied() {
            out.trySend(Out.Died(binder))
        }
    }

    private sealed interface Out {
        class Attach(val listener: IFuneListener) : Out
        class Detach(val binder: IBinder) : Out
        class Died(val binder: IBinder) : Out
        class Retry(val binder: IBinder) : Out
        class Answered(val to: IBinder, val id: Long, val reply: Reply) : Out
        class From(val event: NativeEvent) : Out
        class Slept(val at: Long?, val asker: Asker?) : Out
    }

    private val leaseNanos = leaseMs * MILLI
    private val cmds = Channel<Work>(Channel.UNLIMITED)
    private val out = Channel<Out>(Channel.UNLIMITED)
    private val routes = ConcurrentHashMap<Long, Asker>()
    private val superseded = ConcurrentHashMap<Long, Long>()
    private val entries = HashMap<IBinder, Entry>()
    private val items = LinkedHashMap<KClass<out Item>, Item>()
    private val _state = MutableStateFlow(native.state())
    private val _sound = MutableStateFlow<Sound?>(null)
    private val _ready = MutableStateFlow(0L)
    private val _pauses = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val _ended = MutableStateFlow<Long?>(null)
    private var nextId = 0L
    private var sleepAt: Long? = null
    private var sleepJob: Job? = null
    private var sleepShown: Long? = null

    @Volatile
    private var current = 0L

    val binder: IBinder = Host()

    val state: StateFlow<PlayerState> = _state.asStateFlow()

    val sound: StateFlow<Sound?> = _sound.asStateFlow()

    val ready: StateFlow<Long> = _ready.asStateFlow()

    val pauses: SharedFlow<Unit> = _pauses.asSharedFlow()

    val ended: StateFlow<Long?> = _ended.asStateFlow()

    val generation: Long get() = global(current)

    init {
        for (i in native.items()) remember(i)
        native.listen { out.trySend(Out.From(it)) }
        scope.launch(command) {
            restoreSleep()
            for (w in cmds) {
                due()
                if (w is Cmd) run(w)
            }
        }
        scope.launch(publish) { for (o in out) handle(o) }
    }

    suspend fun call(call: Call): Reply {
        val reply = CompletableDeferred<Reply>()
        cmds.send(Cmd(Own(reply), call))
        return reply.await()
    }

    fun duck(on: Boolean) = native.duck(on)

    fun clearPreference() = native.clearPreference()

    fun releaseDac() = native.releaseDac()

    fun usbGranted(name: String) = native.usbGranted(name)

    fun query(generation: Long, query: Query): Answer {
        val n = when (query) {
            is Query.Rows -> local(query.listing, generation)
            is Query.Sections -> local(query.listing, generation)
            is Query.Jump -> local(query.listing, generation)
            is Query.IndexOf -> local(query.listing, generation)
            is Query.Info, is Query.Ids, is Query.ArtOf, is Query.Photo, is Query.DeleteOffer, is Query.Deleting -> local(null, generation)
            is Query.Pinned, is Query.Favorite, is Query.Offset, is Query.LyricText, is Query.PhotoOf, is Query.Credits, Query.ArtLists, Query.ArtUsage,
            is Query.Browse -> current
            is Query.PickFor -> if (query.track != null) local(null, generation) else current
        }
        val a = try {
            native.query(n, query)
        } catch (e: Expired) {
            throw Expired(generation)
        }
        return if (a is Answer.Paged) Answer.Paged(a.page?.let { it.copy(generation = global(it.generation)) }) else a
    }

    fun art(generation: Long, ref: ArtRef, maxSide: Int): ArtFile? {
        val n = local(null, generation)
        return try {
            native.art(n, ref, maxSide)
        } catch (e: Expired) {
            throw Expired(generation)
        }
    }

    fun photo(generation: Long, id: String, crc: Long, w: Int, h: Int, signal: CancellationSignal?): ArtFile? {
        val n = local(null, generation)
        return try {
            native.photo(n, id, crc, w, h, signal)
        } catch (e: Expired) {
            throw Expired(generation)
        }
    }

    fun pickPreview(tile: Boolean, id: Long, n: Int): ByteArray? = native.pickPreview(tile, id, n)

    private fun global(n: Long): Long = start shl BITS or n

    private fun local(listing: Listing?, generation: Long): Long {
        if (listing != null && listing.live) return current
        val n = generation and MASK
        if (generation ushr BITS != start) throw Expired(generation)
        if (n == current) return n
        val gone = superseded[n] ?: throw Expired(generation)
        if (clock() - gone >= leaseNanos) throw Expired(generation)
        return n
    }

    private fun inward(c: Call): Call = when (c) {
        is Call.PlayListing -> c.copy(generation = local(c.listing, c.generation))
        is Call.EnqueueListing -> c.copy(generation = local(c.listing, c.generation))
        is Call.PlayNextListing -> c.copy(generation = local(c.listing, c.generation))
        is Call.CreatePlaylist -> c.copy(tracks = local(c.tracks))
        is Call.PlaylistAdd -> c.copy(tracks = local(c.tracks))
        is Call.FavoritesAdd -> c.copy(tracks = local(c.tracks))
        is Call.Delete -> c.copy(generation = local(null, c.generation))
        is Call.Request -> c.copy(tracks = local(c.tracks))
        else -> c
    }

    private fun local(t: TrackSet): TrackSet = if (t is TrackSet.Listed) t.copy(generation = local(t.listing, t.generation)) else t

    private fun answer(a: Asker, reply: Reply) {
        when (a) {
            is Peer -> out.trySend(Out.Answered(a.to, a.id, reply))
            is Own -> a.reply.complete(reply)
        }
    }

    private fun run(c: Cmd) {
        val call = try {
            inward(c.call)
        } catch (e: Expired) {
            answer(c.asker, Reply.Expired(e.generation))
            return
        }
        if (call is Call.Sleep) return sleep(c.asker, call.minutes)
        if (c.asker is Peer && (call is Call.Pause || call is Call.Toggle || call is Call.Stop)) _pauses.tryEmit(Unit)
        val id = ++nextId
        routes[id] = c.asker
        native.post(id, call)
    }

    private fun sleep(asker: Asker, minutes: Int) {
        if (minutes !in 0..MAX_SLEEP) return answer(asker, Reply.Failed(Fault.Argument, "sleep $minutes"))
        sleepAt = if (minutes == 0) null else clock() + minutes * MINUTE
        out.trySend(Out.Slept(sleepAt, asker))
        armSleep()
        saveSleep()
    }

    private fun armSleep() {
        sleepJob?.cancel()
        sleepJob = null
        if (sleepAt == null) return
        sleepJob = scope.launch(command) {
            while (true) {
                val at = sleepAt ?: return@launch
                val left = at - clock()
                if (left <= 0) return@launch fire()
                wait((left + MILLI - 1) / MILLI)
            }
        }
    }

    private fun due() {
        val at = sleepAt ?: return
        if (clock() >= at) fire()
    }

    private fun fire() {
        sleepAt = null
        sleepJob?.cancel()
        sleepJob = null
        out.trySend(Out.Slept(null, null))
        _pauses.tryEmit(Unit)
        native.post(++nextId, Call.Pause)
        saveSleep()
        log("sleep timer paused, boot ${clock() / MILLI} mono ${SystemClock.uptimeMillis()}")
    }

    private fun saveSleep() {
        val f = sleepStore ?: return
        if (!f.write("${boot ?: NO_BOOT} ${sleepAt ?: 0}")) log("${f.file.name} not written")
    }

    private fun restoreSleep() {
        val f = sleepStore ?: return
        f.sweep()
        val text = try {
            if (f.file.exists()) f.file.readText() else null
        } catch (e: IOException) {
            return log("${f.file.name} unreadable: ${e.message}, no sleep timer")
        }
        if (text == null) return log("${f.file.name} missing, no sleep timer")
        val parts = text.trim().split(' ')
        val at = parts.getOrNull(1)?.toLongOrNull()
        if (parts.size != 2 || parts[0].isEmpty() || at == null) return log("${f.file.name} not parsed: \"${text.take(TEXT_SHOWN)}\", no sleep timer")
        if (at == 0L) return
        val why = when {
            boot == null || parts[0] == NO_BOOT -> "no boot id"
            parts[0] != boot -> "new boot"
            at <= clock() -> "passed"
            else -> null
        }
        if (why != null) {
            log("sleep timer dropped, $why")
            return saveSleep()
        }
        sleepAt = at
        out.trySend(Out.Slept(at, null))
        armSleep()
    }

    private fun remember(i: Item): Item {
        val item = if (i is Item.Generation) Item.Generation(advance(i.value), i.ready) else i
        items[item::class] = item
        if (item is Item.SoundState) _sound.value = item.sound
        if (item is Item.Generation && item.ready) _ready.value = item.value
        return item
    }

    private fun advance(n: Long): Long {
        if (n != current) {
            if (current != 0L) superseded[current] = clock()
            superseded.entries.removeIf { clock() - it.value >= leaseNanos }
            current = n
        }
        return global(n)
    }

    private fun handle(o: Out) {
        when (o) {
            is Out.Attach -> attach(o.listener)
            is Out.Detach -> entries.remove(o.binder)?.let { unlink(it) }
            is Out.Died -> entries.remove(o.binder)?.let { unlink(it) }
            is Out.Retry -> entries[o.binder]?.let {
                it.waiting = false
                flush(it)
            }
            is Out.Answered -> entries[o.to]?.let { push(it, ReplyKey(o.id), Replied(o.id, o.reply)) }
            is Out.From -> from(o.event)
            is Out.Slept -> slept(o)
        }
    }

    private fun slept(o: Out.Slept) {
        sleepShown = o.at
        val s = _state.value.copy(sleepAtNanos = o.at)
        _state.value = s
        for (entry in entries.values.toList()) push(entry, STATED, Stated(s))
        when (val a = o.asker) {
            is Peer -> entries[a.to]?.let { push(it, ReplyKey(a.id), Replied(a.id, Reply.Done)) }
            is Own -> a.reply.complete(Reply.Done)
            null -> Unit
        }
    }

    private fun from(e: NativeEvent) {
        when (e) {
            is NativeEvent.State -> {
                if (e.state.playing || e.state.track != _ended.value || e.state.anchor.frame != 0L) _ended.value = null
                val s = e.state.copy(sleepAtNanos = sleepShown)
                val turned = s.playing && !_state.value.playing
                _state.value = s
                for (entry in entries.values.toList()) push(entry, STATED, Stated(s))
                if (turned && sleepShown?.let { clock() >= it } == true) cmds.trySend(Due)
            }
            is NativeEvent.Event -> {
                val ev = e.event
                if (ev is EngineEvent.Ended && atEnd(_state.value, ev.track)) _ended.value = ev.track
                for (entry in entries.values.toList()) {
                    entry.seq += 1L + e.skipped
                    entry.events++
                    push(entry, EventKey(entry.seq), Evented(entry.seq, e.event))
                }
            }
            is NativeEvent.Change -> {
                val item = remember(e.item)
                for (entry in entries.values.toList()) push(entry, item::class, Changed(item))
            }
            is NativeEvent.Done -> routes.remove(e.id)?.let { a ->
                val reply = e.reply.let { if (it is Reply.Expired) Reply.Expired(global(it.generation)) else it }
                when (a) {
                    is Peer -> entries[a.to]?.let { push(it, ReplyKey(a.id), Replied(a.id, reply)) }
                    is Own -> a.reply.complete(reply)
                }
            }
        }
    }

    private fun atEnd(s: PlayerState, track: Long): Boolean =
        !s.playing && s.track == track && s.repeat == Repeat.Off && s.index == s.queueSize - 1 && s.anchor.frame == 0L

    private fun attach(listener: IFuneListener) {
        val b = listener.asBinder()
        val entry = entries[b] ?: Entry(listener).also {
            try {
                b.linkToDeath(it, 0)
            } catch (x: RemoteException) {
                return
            }
            entries[b] = it
        }
        push(entry, STATED, Stated(_state.value))
        for (item in items.values) push(entry, item::class, Changed(item))
        push(entry, ATTACHED, Attached(entry.seq))
    }

    private fun unlink(e: Entry) {
        runCatching { e.binder.unlinkToDeath(e, 0) }
    }

    private fun push(e: Entry, key: Any, p: Push) {
        if (key === ATTACHED) e.pending.remove(key)
        e.pending[key] = p
        if (e.events > EVENTS) {
            val oldest = e.pending.keys.first { it is EventKey }
            e.pending.remove(oldest)
            e.events--
        }
        flush(e)
    }

    private fun flush(e: Entry) {
        if (e.waiting) return
        val walk = e.pending.values.iterator()
        while (walk.hasNext()) {
            val p = walk.next()
            try {
                send(e.listener, p)
            } catch (x: RemoteException) {
                if (x is DeadObjectException && !e.binder.isBinderAlive) {
                    entries.remove(e.binder)
                    unlink(e)
                    return
                }
                e.waiting = true
                scope.launch(publish) {
                    delay(RETRY_MS)
                    out.send(Out.Retry(e.binder))
                }
                return
            }
            walk.remove()
            if (p is Evented) e.events--
        }
    }

    private fun send(l: IFuneListener, p: Push) {
        when (p) {
            is Attached -> l.attached(p.seq)
            is Replied -> l.reply(p.id, ReplyP(p.reply))
            is Stated -> l.state(StateP(p.state))
            is Evented -> l.event(p.seq, EventP(p.event))
            is Changed -> l.flow(ItemP(p.item))
        }
    }

    private inner class Host : IFune.Stub() {
        override fun attach(listener: IFuneListener?) {
            ours()
            if (listener != null) out.trySend(Out.Attach(listener))
        }

        override fun detach(listener: IFuneListener?) {
            ours()
            if (listener != null) out.trySend(Out.Detach(listener.asBinder()))
        }

        override fun call(listener: IFuneListener?, id: Long, call: CallP?) {
            ours()
            if (listener != null && call != null) cmds.trySend(Cmd(Peer(listener.asBinder(), id), call.value))
        }

        private fun ours() {
            val uid = Binder.getCallingUid()
            if (uid != Process.myUid()) throw SecurityException("uid $uid refused")
        }
    }

    private companion object {
        const val BITS = 32
        const val MASK = 0xFFFFFFFFL
        const val MILLI = 1_000_000L
        const val RETRY_MS = 1_000L
        const val EVENTS = 256
        const val MAX_SLEEP = 999
        const val MINUTE = 60_000_000_000L
        const val NO_BOOT = "-"
        const val TEXT_SHOWN = 64
        val STATED = Any()
        val ATTACHED = Any()
    }
}
