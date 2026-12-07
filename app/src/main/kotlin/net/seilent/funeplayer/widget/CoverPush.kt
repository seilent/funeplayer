package net.seilent.funeplayer.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.Log
import android.view.Display
import android.widget.RemoteViews
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.art.decodeArt
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.Page
import net.seilent.funekit.api.PlayerState
import net.seilent.funeplayer.engine.EngineArt
import net.seilent.funeplayer.engine.FuneEngine
import net.seilent.funeplayer.wire.Answer
import net.seilent.funeplayer.wire.Query
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.math.min
import kotlin.math.sqrt

interface CoverSource {
    val state: StateFlow<PlayerState>
    val ready: StateFlow<Long>
    val generation: Long
    val log: (String) -> Unit

    fun page(generation: Long, index: Int): Page?

    fun art(generation: Long, ref: ArtRef, side: Int): ByteArray?
}

interface CoverHost {
    fun ids(): IntArray

    fun dp(id: Int): Pair<Float, Float>?

    fun density(): CoverDensity.Pick

    fun views(state: CoverState, widthPx: Int, heightPx: Int): RemoteViews

    fun playViews(state: CoverState): RemoteViews

    fun full(id: Int, views: RemoteViews)

    fun partial(id: Int, views: RemoteViews)
}

private data class CoverKey(val track: Long?, val playing: Boolean, val revision: Long, val index: Int, val ready: Long)

class CoverPush(
    private val host: CoverHost,
    private val store: CoverStore,
    private val scope: CoroutineScope,
    private val sender: CoroutineDispatcher,
    private val io: CoroutineDispatcher,
    private val log: (String, Throwable?) -> Unit,
) {
    private enum class Want { Partial, Full }

    private class Kept(val track: Long, val art: HashMap<Int, Bitmap> = HashMap())

    private val lock = Any()
    private var source: CoverSource? = null
    private var job: Job? = null
    private val wants = LinkedHashMap<Int, Want>()
    private val dones = ArrayList<() -> Unit>()
    private val fulls = HashSet<Int>()
    private val trigger = Channel<Unit>(Channel.CONFLATED)
    private var kept: Kept? = null
    private var ended = false
    private var every = false

    private val loop = scope.launch(sender) {
        store.sweep()
        while (true) {
            trigger.receive()
            drain()
        }
    }

    fun start(source: CoverSource) {
        synchronized(lock) {
            this.source = source
            resume()
        }
    }

    private fun resume() {
        val src = source ?: return
        if (ended) return
        if (job == null) job = scope.launch(sender) { follow(src) }
    }

    fun stop() {
        synchronized(lock) {
            job?.cancel()
            job = null
        }
    }

    fun request(ids: IntArray, full: Boolean, done: () -> Unit) {
        val now = synchronized(lock) {
            if (!ended) {
                for (id in ids) want(id, if (full) Want.Full else Want.Partial)
                dones += done
                resume()
            }
            ended
        }
        if (now) done() else trigger.trySend(Unit)
    }

    fun redraw(done: () -> Unit) {
        val now = synchronized(lock) {
            if (!ended) {
                every = true
                dones += done
                resume()
            }
            ended
        }
        if (now) done() else trigger.trySend(Unit)
    }

    fun drop(ids: IntArray) {
        synchronized(lock) {
            for (id in ids) {
                wants.remove(id)
                fulls.remove(id)
            }
        }
    }

    private fun want(id: Int, w: Want) {
        if (wants[id] != Want.Full) wants[id] = w
    }

    private fun wantAll(w: Want, except: Int? = null) {
        val ids = host.ids()
        if (ids.isEmpty()) return
        synchronized(lock) {
            if (ended) return
            for (id in ids) if (id != except) want(id, w)
        }
        trigger.trySend(Unit)
    }

    private suspend fun follow(source: CoverSource) = coroutineScope {
        var last: CoverKey? = null
        var pending: Job? = null
        combine(source.state, source.ready) { s, r -> CoverKey(s.track, s.playing, s.queueRevision, s.index, r) }
            .distinctUntilChanged()
            .collect { k ->
                val prev = last
                last = k
                if (prev != null && prev.copy(playing = k.playing) == k) {
                    wantAll(Want.Partial)
                } else {
                    pending?.cancel()
                    pending = launch {
                        delay(DEBOUNCE_MS)
                        wantAll(Want.Full)
                    }
                }
            }
    }

    private suspend fun drain() {
        val (batch, finished, all) = synchronized(lock) {
            if (ended) return
            val b = LinkedHashMap(wants)
            wants.clear()
            val d = ArrayList(dones)
            dones.clear()
            Triple(b, d, every).also { every = false }
        }
        try {
            if (all) for (id in host.ids()) if (batch[id] != Want.Full) batch[id] = Want.Partial
            var shown: Shown? = null
            for ((id, w) in batch) {
                val full = synchronized(lock) {
                    if (ended) return
                    w == Want.Full || id !in fulls
                }
                if (full) fullSend(id)?.let { shown = it } else partialSend(id)
            }
            shown?.let { store.write(it.state, it.side) }
        } finally {
            for (d in finished) d()
        }
    }

    private fun end() {
        val left = synchronized(lock) {
            ended = true
            every = false
            job?.cancel()
            job = null
            wants.clear()
            ArrayList(dones).also { dones.clear() }
        }
        loop.cancel()
        for (d in left) d()
    }

    private fun snapshot(playing: Boolean): CoverState {
        val s = store.read()
        return if (s.track == null) CoverState.NONE else s.copy(playing = playing)
    }

    private class Shown(val state: CoverState, val side: Int)

    private suspend fun fullSend(id: Int): Shown? {
        val picked = host.density()
        if (picked.changed) wantAll(Want.Full, except = id)
        val (w, h) = host.dp(id)?.let { CoverSize.px(it, picked.density) } ?: return null
        val src = synchronized(lock) { source }
        val st = src?.state?.value
        if (src == null || st == null) return send(id, snapshot(false), w, h)
        if (st.track == null) return send(id, CoverState.NONE, w, h)
        if (src.ready.value == 0L) return send(id, snapshot(st.playing), w, h)
        val shown = live(src, st, CoverLayout.of(w, h).art.w)
        if (shown == null) return if (synchronized(lock) { id in fulls }) null else send(id, snapshot(st.playing), w, h)
        send(id, shown.state, w, h)
        return shown
    }

    private suspend fun live(src: CoverSource, st: PlayerState, artSide: Int): Shown? {
        val track = st.track ?: return null
        val g = src.generation
        val row = withContext(io) {
            val page = src.page(g, st.index)
            page?.rows?.firstOrNull()?.takeIf { page.revision == st.queueRevision && it.id == track }
        } ?: return null
        val side = min(artSide, MAX_SIDE)
        val art = art(track, side, src.log) { row.art?.let { ref -> withContext(io) { src.art(g, ref, side) } } }
        return Shown(CoverState(track, row.title, row.sub, st.playing, art), side)
    }

    private suspend fun art(track: Long, side: Int, note: (String) -> Unit, bytes: suspend () -> ByteArray?): Bitmap? {
        val k = kept?.takeIf { it.track == track } ?: Kept(track).also { kept = it }
        k.art[side]?.let { return it }
        val raw = try {
            bytes()
        } catch (e: IOException) {
            note("cover art $track at $side px: $e")
            return null
        } ?: return null
        val argb = decodeArt(raw, side)
        if (argb == null) {
            note("cover art $track at $side px: does not decode")
            return null
        }
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.RGB_565)
        Canvas(out).also { it.drawColor(Tok.color_bg.toInt()) }.drawBitmap(argb, 0f, 0f, null)
        argb.recycle()
        k.art[side] = out
        return out
    }

    private fun send(id: Int, s: CoverState, w: Int, h: Int): Shown? {
        host.full(id, host.views(s, w, h))
        synchronized(lock) { fulls += id }
        return null
    }

    private fun partialSend(id: Int) {
        val src = synchronized(lock) { source }
        val st = src?.state?.value
        val s = if (st == null) snapshot(false) else CoverState(st.track, "", "", st.playing, null)
        host.partial(id, host.playViews(s))
    }

    companion object {
        private const val TAG = "fp-player"
        private val made = Any()
        private var live: Live? = null

        private class Live(val push: CoverPush, val scope: CoroutineScope, val sender: ExecutorCoroutineDispatcher)

        private fun get(context: Context): Live? = synchronized(made) {
            live ?: make(context.applicationContext, Build.VERSION.SDK_INT) { AppWidgetManager.getInstance(it) }?.also { live = it }
        }

        private fun make(app: Context, sdk: Int, manager: (Context) -> AppWidgetManager?): Live? {
            if (sdk < Build.VERSION_CODES.S) return null
            val m = manager(app) ?: return null
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) live(app, m) else null
        }

        @RequiresApi(Build.VERSION_CODES.S)
        private fun live(app: Context, m: AppWidgetManager): Live {
            val log: (String, Throwable?) -> Unit = { msg, e -> Log.w(TAG, msg, e) }
            val scope = CoroutineScope(SupervisorJob() + CoroutineExceptionHandler { _, e -> stopped(e) })
            val sender = Executors.newSingleThreadExecutor { Thread(it, "fp-cover") }.asCoroutineDispatcher()
            val host = WidgetHost(app, m, log)
            val store = CoverStore(File(app.noBackupFilesDir, "cover"), log)
            return Live(CoverPush(host, store, scope, sender, Dispatchers.IO, log), scope, sender)
        }

        internal fun starts(app: Context, sdk: Int, manager: (Context) -> AppWidgetManager?): Boolean =
            make(app, sdk, manager)?.also { it.close() } != null

        private fun Live.close() {
            scope.cancel()
            sender.close()
        }

        internal fun reset() {
            synchronized(made) {
                live?.close()
                live = null
            }
        }

        private fun stopped(e: Throwable) {
            if (e is VirtualMachineError) throw e
            Log.e(TAG, "fp-cover stopped", e)
            synchronized(made) { live }?.push?.end()
        }

        fun start(context: Context, engine: FuneEngine) {
            val p = get(context) ?: return
            p.scope.launch(p.sender) { p.push.start(EngineCover(engine)) }
        }

        fun request(context: Context, ids: IntArray, full: Boolean, done: () -> Unit) {
            val p = get(context) ?: return done()
            p.push.request(ids, full, done)
        }

        fun redraw(context: Context, done: () -> Unit) {
            val p = get(context) ?: return done()
            p.push.redraw(done)
        }

        fun run(context: Context, block: suspend () -> Unit, then: () -> Unit) {
            val p = get(context) ?: return then()
            p.scope.launch {
                try {
                    block()
                } finally {
                    then()
                }
            }
        }

        fun drop(context: Context, ids: IntArray) {
            get(context)?.push?.drop(ids)
        }

        fun stop() {
            synchronized(made) { live }?.push?.stop()
        }

        const val DEBOUNCE_MS = 250L
        const val MAX_ART_BYTES = 480000
        private const val BYTES_565 = 2
        val MAX_SIDE: Int = sqrt((MAX_ART_BYTES / BYTES_565).toDouble()).toInt()
    }
}

private class EngineCover(private val engine: FuneEngine) : CoverSource {
    override val state: StateFlow<PlayerState> = engine.state
    override val ready: StateFlow<Long> = engine.ready
    override val generation: Long get() = engine.generation
    override val log: (String) -> Unit = engine.log

    override fun page(generation: Long, index: Int): Page? =
        (engine.query(generation, Query.Rows(Listing.Queue, index, 1)) as Answer.Paged).page

    override fun art(generation: Long, ref: ArtRef, side: Int): ByteArray? = EngineArt.raw(engine, generation, ref, side)
}

@RequiresApi(Build.VERSION_CODES.S)
private class WidgetHost(private val context: Context, private val manager: AppWidgetManager, private val log: (String, Throwable?) -> Unit) : CoverHost {
    private val component = ComponentName(context, CoverWidget::class.java)
    private val kept by lazy { CoverDensity(File(context.noBackupFilesDir, "cover"), log) }
    private var told = false

    override fun ids(): IntArray = manager.getAppWidgetIds(component)

    override fun dp(id: Int): Pair<Float, Float> = CoverSize.dp(manager.getAppWidgetOptions(id))

    override fun density(): CoverDensity.Pick = kept.pick(found(), context.resources.displayMetrics.density)

    private fun found(): Float? {
        val dm = context.getSystemService(DisplayManager::class.java)
        val displays = dm.displays
        val id = CoverSize.cover(displays.map { it.displayId to it.flags })
        if (id == Display.DEFAULT_DISPLAY) {
            if (!told) {
                told = true
                log("cover display not found, the kept or default density taken", null)
            }
            return null
        }
        val d = displays.firstOrNull { it.displayId == id } ?: return null
        return context.createDisplayContext(d).resources.displayMetrics.density
    }

    override fun views(state: CoverState, widthPx: Int, heightPx: Int): RemoteViews =
        CoverViews.build(context.packageName, state, widthPx, heightPx, clicks = CoverClicks.of(context, state))

    override fun playViews(state: CoverState): RemoteViews = CoverViews.playState(context.packageName, state, CoverClicks.of(context, state))

    override fun full(id: Int, views: RemoteViews) = manager.updateAppWidget(id, views)

    override fun partial(id: Int, views: RemoteViews) = manager.partiallyUpdateAppWidget(id, views)
}
