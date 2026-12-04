package net.seilent.funeplayer.engine

import android.content.SharedPreferences
import android.os.Process
import net.seilent.funekit.artist.Agent
import net.seilent.funekit.artist.ArtBlocks
import net.seilent.funekit.artist.ArtCache
import net.seilent.funekit.artist.ArtCrops
import net.seilent.funekit.artist.ArtExtension
import net.seilent.funekit.artist.ArtPicks
import net.seilent.funekit.artist.ArtistArt
import net.seilent.funekit.artist.Backdrop
import net.seilent.funekit.artist.BrowseFeed
import net.seilent.funekit.artist.BrowseSink
import net.seilent.funekit.artist.Clock
import net.seilent.funekit.artist.Codec
import net.seilent.funekit.artist.Crop
import net.seilent.funekit.artist.GalleryStore
import net.seilent.funekit.artist.Http
import net.seilent.funekit.artist.HttpRun
import net.seilent.funekit.artist.Names
import net.seilent.funekit.artist.Offer
import net.seilent.funekit.artist.Offered
import net.seilent.funekit.artist.PickLink
import net.seilent.funekit.artist.Rect
import net.seilent.funekit.artist.Size
import net.seilent.funekit.artist.Sources
import net.seilent.funekit.artist.StoreException
import net.seilent.funekit.artist.Targets
import net.seilent.funekit.artist.Tile
import net.seilent.funeplayer.artist.PlayerHost
import net.seilent.funeplayer.wire.Answer
import net.seilent.funeplayer.wire.ArtRow
import net.seilent.funeplayer.wire.ArtSource
import net.seilent.funeplayer.wire.ArtUse
import net.seilent.funeplayer.wire.ArtView
import net.seilent.funeplayer.wire.Call
import net.seilent.funeplayer.wire.Item
import net.seilent.funeplayer.wire.PhotoCredit
import net.seilent.funeplayer.wire.PhotoRef
import net.seilent.funeplayer.wire.PickOffer
import net.seilent.funeplayer.wire.PickWindow
import net.seilent.funeplayer.wire.Reply
import net.seilent.funeplayer.wire.TileRef
import net.seilent.funeplayer.wire.Wire
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicLong

class Photos(
    http: Http,
    codec: Codec,
    private val files: File,
    agent: () -> Agent,
    private val prefs: SharedPreferences,
    time: Clock,
    private val clock: () -> Long,
    private val online: () -> Boolean,
    private val unmetered: () -> Boolean,
    private val exec: ExecutorService,
    private val acts: ExecutorService,
    target: () -> String?,
    private val keepTarget: (String) -> Unit,
    out: (String) -> Unit = {},
    private val space: () -> Long = { files.usableSpace },
    private val pickin: File = File(files, Wire.PICKIN),
    private val browses: ExecutorService = Executors.newCachedThreadPool { r -> Thread(r, BROWSE_THREAD).apply { isDaemon = true } },
    private val extensions: List<ArtExtension> = emptyList(),
    private val fetching: () -> Boolean = { true },
) {
    data class Want(val name: String, val mbid: String?)

    private val extIds = extensions.map { it.source }

    private val sourceIds = PlayerHost.ids(extIds)

    private val log: (String) -> Unit = { out(it.replace(SECRET, SECRET_SHOWN)) }

    private class Run(val list: List<Want>) {
        val http = HttpRun()
    }

    private class Browse(val id: Long) {
        val run = HttpRun()
        val sections = ArrayList<String>()
        val tiles = ArrayList<Pair<String, Tile>>()
        val held = HashMap<String, MutableList<Pair<String, Tile>>>()
        val released = HashSet<String>()
        val lines = LinkedHashMap<String, String>()
        var ended = false
        var revision = 0L
    }

    private class Shown(val offer: Offer, val preview: ByteArray?, val w: Int, val h: Int, val window: Rect?, val faceY: Int?) {
        fun wire() = PickOffer(offer.kind, offer.label, offer.title, w, h, window?.let { PickWindow(it.x, it.y, it.w, it.h) }, faceY)
    }

    private class Offering(val id: Long) {
        val run = HttpRun()

        @Volatile
        var shown: List<Shown> = emptyList()
    }

    private val lock = Any()
    private var running: Run? = null
    private var finished: List<Want>? = null
    private var asked: List<Want>? = null
    private var upgraded: List<Want>? = null
    private var onScreen: Want? = null
    private val artRev = AtomicLong()
    private val ids = AtomicLong()
    private val open = LinkedHashMap<Long, Browse>()
    private var offering: Offering? = null

    @Volatile
    private var phone: Size? = Size.parse(target())

    @Volatile
    var onLanded: () -> Unit = {}

    @Volatile
    var onBrowse: (Item.BrowseState) -> Unit = {}

    @Volatile
    private var due = false

    val art: ArtistArt by lazy {
        ArtistArt(
            http, codec, ArtCache(File(files, ART)), { sources() }, agent(), clock = clock, time = time, online = online,
            blocks = ArtBlocks(File(files, BLOCKS), log = log), picks = ArtPicks(File(files, PICKS), ArtCrops(File(files, CROPS), log), log),
            gallery = GalleryStore(File(files, GALLERY)), log = log, targets = { Targets(phone = phone) }, extensions = extensions,
        )
    }

    fun ref(name: String, mbid: String?): PhotoRef? {
        val a = art
        val e = a.cachedEntry(name, mbid) ?: return null
        val crc = a.cache.sha(e).take(CRC_DIGITS).toLongOrNull(HEX) ?: 0L
        return PhotoRef(
            "$FETCHED${e.key} ${e.at}", crc, e.name, Sources.label(e.source), e.credit?.author.orEmpty(), e.credit?.page.orEmpty(),
            mbid == null && a.wrongArtistOffered(e, name), a.picked(e),
        )
    }

    fun act(block: () -> Unit): Boolean = try {
        acts.execute(block)
        true
    } catch (e: RejectedExecutionException) {
        false
    }

    fun block(id: String, wrong: Boolean): String {
        val (key, at) = keyOf(id) ?: return CHANGED
        val a = art
        val e = a.cache.hit(key)?.takeIf { it.at == at } ?: return CHANGED
        if (wrong && !a.wrongArtistOffered(e)) return NOT_OFFERED
        if (!wrong && a.picked(e)) return blockPick(e)
        if (wrong) {
            val by = a.resolvedBy(e)
            a.blocks.add(ArtBlocks.Reject(e.key, e.mbid, by, e.name, clock(), channel = e.channel))
            log("photo wrong artist ${e.name} ${e.mbid} by $by")
        } else {
            val s = a.withSha(e)
            a.blocks.add(ArtBlocks.Block(s.key, s.mbid, s.source, a.imageId(s), s.sha, s.name, clock()))
            log("photo block ${e.name} ${e.source} ${a.imageId(s)}")
        }
        saving("blocks") { a.blocks.save() }
        saving("cache") { a.forget(e) }
        again()
        return if (wrong) MARKED else BLOCKED
    }

    private fun blockPick(e: ArtCache.Entry): String {
        val a = art
        val p = a.picks.byCache(e.key) ?: return CHANGED
        val s = a.withSha(e)
        val at = clock()
        for (k in p.keys) a.blocks.add(ArtBlocks.Block(k, p.mbid, s.source, a.imageId(s), s.sha, p.name, at))
        a.picks.add(p.copy(kind = ArtPicks.NONE, was = p.kind, failedAt = null))
        log("photo block pick ${p.name} ${s.source} ${a.imageId(s)}")
        saving("blocks") { a.blocks.save() }
        saving("cache") { a.forget(e.key) }
        saving("picks") { a.picks.save() }
        again()
        return BLOCKED
    }

    fun unblock(key: String, at: Long, wrong: Boolean) {
        val a = art
        val r = a.blocks.records().firstOrNull { it.key == key && it.at == at && (it is ArtBlocks.Reject) == wrong } ?: return
        if (r is ArtBlocks.Block) {
            a.picks.none(r.key)?.takeIf { it.source == r.source && it.id == r.id }?.let { p ->
                a.blocks.records().filter { it is ArtBlocks.Block && it != r && it.key in p.keys && it.at == r.at && it.source == r.source && it.id == r.id }.forEach { a.blocks.remove(it) }
                a.picks.add(p.copy(kind = p.was, was = ""))
                saving("picks") { a.picks.save() }
            }
        }
        if (r is ArtBlocks.Reject) {
            saving("names") { a.forgetName(r.resolvedBy) }
            saving("cache") {
                a.forget("name:${Names.fold(r.name)}")
                a.forget("name:${Names.fold(r.resolvedBy)}")
            }
        }
        saving("cache") { a.forget(r.key) }
        a.blocks.remove(r)
        saving("blocks") { a.blocks.save() }
        log("photo unblock ${r.name}")
        again()
    }

    fun lists(): Answer.ArtLists {
        val a = art
        val missing = a.galleryMissing()
        return Answer.ArtLists(
            a.blocks.records().map { r -> ArtRow(r.name, blockLine(r), r.key, r.at, if (r is ArtBlocks.Reject) ArtRow.REJECT else ArtRow.BLOCK) },
            a.picks.list().map { p -> ArtRow(p.name, pickLine(p, missing), p.key, p.at, p.kind) },
        )
    }

    fun state(): Item.ArtState {
        val a = art
        val lit = onIds()
        val keyed = fanartKey().isNotBlank()
        val rows = orderIds().map { id ->
            ArtSource(id, Sources.label(id), id in lit, keyed.takeIf { id == Sources.FANART_TV })
        }
        return Item.ArtState(ArtView(a.blocks.records().size, a.picks.list().size, artRev.get(), rows))
    }

    fun sources(): Sources = PlayerHost.sources(onIds(), orderIds(), fanartKey(), extIds)

    fun setSources(order: List<String>, on: List<String>) {
        val moved = order.filter { it in sourceIds }.distinct()
        val left = ArrayDeque(moved)
        val full = orderIds().map { if (it in moved) left.removeFirst() else it }
        val e = prefs.edit()
        for (id in sourceIds) e.putBoolean(id, id in on)
        e.putString(SOURCE_ORDER, full.joinToString(",")).apply()
        log("photo sources ${full.filter { it in on }.joinToString(",")}")
        again()
    }

    fun setKey(key: String) {
        prefs.edit().putString(FANART_KEY, key.trim()).apply()
        again()
    }

    fun clear(source: String?): Int {
        val a = art
        val gone = try {
            if (source == null) a.clearAll() else a.clearSource(source)
        } catch (e: StoreException) {
            log("photo clear ${source ?: "all"} not saved: ${e.message}")
            emptyList()
        }
        log("photo clear ${source ?: "all"} ${gone.size}")
        again()
        return gone.size
    }

    fun usage(): Answer.ArtUsage {
        val u = art.usage()
        val total = u[null]
        return Answer.ArtUsage(ArtUse(total?.photos ?: 0, total?.bytes ?: 0L), u.entries.mapNotNull { (k, v) -> k?.let { it to ArtUse(v.photos, v.bytes) } }.toMap())
    }

    private fun onIds(): Set<String> = sourceIds.filterTo(HashSet()) { prefs.getBoolean(it, it in PlayerHost.SOURCES.enabled || it in extIds) }

    private fun orderIds(): List<String> = PlayerHost.order(prefs.getString(SOURCE_ORDER, null), sourceIds)

    private fun fanartKey(): String = prefs.getString(FANART_KEY, null).orEmpty()

    private fun blockLine(r: ArtBlocks.Record): String = when (r) {
        is ArtBlocks.Block -> Sources.label(r.source)
        is ArtBlocks.Reject -> WRONG_ARTIST
        is ArtBlocks.Drop -> ""
    }

    private fun pickLine(p: ArtPicks.Pick, missing: Set<String>): String = when {
        p.kind == ArtPicks.NONE || (p.source == Sources.GALLERY && p.sha in missing) -> NO_IMAGE
        p.failedAt != null -> ArtRow.BROKEN
        else -> Sources.label(p.source)
    }

    private fun saving(step: String, write: () -> Unit) {
        try {
            write()
        } catch (e: StoreException) {
            log("photo $step not saved: ${e.message}")
        }
    }

    private fun again() {
        artRev.incrementAndGet()
        synchronized(lock) {
            running?.http?.cancel()
            running = null
            finished = null
        }
    }

    fun picked(name: String, mbid: String?): String? = art.picks.of(mbid, name)?.kind

    fun browse(name: String, mbid: String?, px: Int, query: String): Long {
        val q = query.trim().ifEmpty { name }
        val tag = mbid.takeIf { Names.fold(q) == Names.fold(name) }
        val b = Browse(ids.incrementAndGet())
        synchronized(lock) {
            open[b.id] = b
            while (open.size > BROWSES) open.remove(open.keys.first())?.run?.cancel()
        }
        val sink = object : BrowseSink {
            override fun sections(order: List<String>) = browsed(b) {
                b.sections.clear()
                b.sections += order.map(::labelOf).distinct()
            }

            override fun tile(section: String, t: Tile) = browsed(b) {
                val held = extensionOf(section)?.takeIf { section != it.sections.first() && it.source !in b.released }
                if (held != null) b.held.getOrPut(held.source) { ArrayList() }.add(labelOf(section) to t) else b.tiles.add(labelOf(section) to t)
            }

            override fun sectionDone(section: String) {
                val ext = extensionOf(section)?.takeIf { section == it.sections.first() } ?: return
                browsed(b) {
                    b.released += ext.source
                    b.held.remove(ext.source)?.let(b.tiles::addAll)
                }
            }

            override fun search(outcome: BrowseFeed.Search) {
                if (outcome !is BrowseFeed.Search.Unavailable) return
                val ext = extensions.singleOrNull { it.sections.size > 1 } ?: return
                val label = Sources.label(ext.source)
                browsed(b) { b.lines[label] = "$label $SEARCH_UNAVAILABLE" }
            }
        }
        try {
            browses.execute {
                log("photo browse $q")
                try {
                    b.run.on { art.browse(q, tag, px, sink, browses) }
                } catch (e: IOException) {
                    if (!b.run.cancelled) log("photo browse $q: $e")
                } catch (e: RuntimeException) {
                    log("photo browse $q: $e")
                }
                browsed(b) { b.ended = true }
            }
        } catch (e: RejectedExecutionException) {
            log("photo browse stopped: $e")
            browsed(b) { b.ended = true }
        }
        return b.id
    }

    private fun browsed(b: Browse, change: () -> Unit) {
        val rev = synchronized(b) {
            change()
            ++b.revision
        }
        if (!b.run.cancelled) onBrowse(Item.BrowseState(b.id, rev))
    }

    fun tiles(session: Long, from: Int): Answer.Browse {
        val b = synchronized(lock) { open[session] } ?: return Answer.Browse(emptyList(), emptyList(), true)
        return synchronized(b) {
            val f = from.coerceIn(0, b.tiles.size)
            Answer.Browse(b.sections.toList(), (f until b.tiles.size).map { TileRef(b.tiles[it].first, b.tiles[it].second.caption, it) }, b.ended, b.lines.toMap())
        }
    }

    private fun extensionOf(section: String): ArtExtension? = extensions.firstOrNull { section in it.sections }

    private fun labelOf(section: String): String = Sources.label(extensionOf(section)?.source ?: section)

    fun cancel(id: Long) {
        synchronized(lock) {
            open.remove(id)?.run?.cancel()
            offering?.takeIf { id == Call.ArtStop.OFFER || it.id == id }?.let {
                it.run.cancel()
                offering = null
            }
        }
    }

    fun preview(tile: Boolean, id: Long, n: Int): ByteArray? {
        if (tile) {
            val b = synchronized(lock) { open[id] } ?: return null
            return synchronized(b) { b.tiles.getOrNull(n)?.second?.preview }
        }
        val o = synchronized(lock) { offering?.takeIf { it.id == id } } ?: return null
        return o.shown.getOrNull(n)?.preview
    }

    fun offer(c: Call.ArtOffer, done: (Reply) -> Unit): Boolean {
        val o = Offering(ids.incrementAndGet())
        synchronized(lock) {
            offering?.run?.cancel()
            offering = o
        }
        val file = c.file
        val link = c.link
        val src = file?.let(::staged)
        val tile = if (file == null && link == null) synchronized(lock) { open[c.session] }?.let { b -> synchronized(b) { b.tiles.getOrNull(c.tile)?.second } } else null
        return try {
            browses.execute {
                val r = try {
                    o.run.on {
                        val got = when {
                            file != null -> src?.let { art.galleryOffer(it, file) } ?: Offered.Refused(PickLink.NOT_IMAGE)
                            link != null -> art.offer(link)
                            else -> tile?.let { art.take(it) }
                        }
                        shown(o, got, c.name)
                    }
                } catch (e: IOException) {
                    Reply.Offers(o.id, emptyList(), PickLink.UNREACHABLE)
                } catch (e: RuntimeException) {
                    log("photo offer: $e")
                    Reply.Offers(o.id, emptyList(), PickLink.UNREACHABLE)
                }
                if (o.run.cancelled) {
                    log("photo offer cancelled")
                    done(Reply.Offers(o.id, emptyList()))
                } else {
                    done(r)
                }
            }
            true
        } catch (e: RejectedExecutionException) {
            false
        }
    }

    private fun staged(name: String): ByteArray? {
        if (!STAGED.matches(name)) return null
        val f = File(pickin, name)
        return try {
            f.readBytes()
        } catch (e: IOException) {
            log("photo gallery read: $e")
            null
        } finally {
            f.delete()
        }
    }

    private fun shown(o: Offering, got: Offered?, name: String): Reply.Offers {
        if (got == null) return Reply.Offers(o.id, emptyList())
        if (got is Offered.Refused) return Reply.Offers(o.id, emptyList(), got.reason)
        val shown = (got as Offered.Ok).offers.mapNotNull { offer ->
            if (o.run.cancelled) return Reply.Offers(o.id, emptyList())
            if (offer.kind == ArtPicks.ARTIST) {
                val src = offer.mbid?.let { m ->
                    try {
                        art.previewArtist(name.ifBlank { offer.title }, m, FETCH_W, FETCH_H)
                    } catch (e: StoreException) {
                        log("photo preview not saved: ${e.message}")
                        null
                    } catch (e: IOException) {
                        if (o.run.cancelled) return Reply.Offers(o.id, emptyList())
                        null
                    }
                }
                src?.let { prepared(offer, it, false) } ?: Shown(offer, null, 0, 0, null, null)
            } else {
                offer.src?.let { prepared(offer, it, true) }
            }
        }
        if (shown.isEmpty()) return Reply.Offers(o.id, emptyList(), PickLink.NOT_IMAGE)
        o.shown = shown
        return Reply.Offers(o.id, shown.map { it.wire() })
    }

    private fun prepared(offer: Offer, src: ByteArray, drag: Boolean): Shown? {
        val p = art.codec.decode(src, SIDE_FLOOR) ?: return null
        try {
            val face = p.face()?.second
            val r = Crop.rect(p.w, p.h, FETCH_W, FETCH_H, face)
            if (!drag) return Shown(offer, p.jpeg(r, r.w, r.h, QUALITY), r.w, r.h, null, null)
            return Shown(offer, p.jpeg(Rect(0, 0, p.w, p.h), p.w, p.h, QUALITY), p.w, p.h, r, face?.toInt())
        } finally {
            p.release()
        }
    }

    fun pick(c: Call.ArtPick): Boolean {
        val o = synchronized(lock) { offering?.takeIf { it.id == c.offer } } ?: return false
        val s = o.shown.getOrNull(c.n) ?: return false
        val offer = s.offer
        val a = art
        val (k, k2) = ArtPicks.keys(c.name, c.mbid, c.library)
        val mbid = if (offer.kind == ArtPicks.ARTIST) offer.mbid else Names.mbid(c.mbid)
        val p = ArtPicks.Pick(k, k2, c.name.trim(), offer.kind, offer.source, offer.url, offer.id, offer.src?.let { ArtCache.sha256(it) }.orEmpty(), offer.credit, mbid, clock())
        val point = c.window?.let { w -> Crop.point(s.w, s.h, Rect(w.x, w.y, w.w, w.h), s.faceY?.toDouble()) }
        saving("pick") {
            a.picks.list().filter { x -> x.keys.any { it in p.keys } }.forEach { old -> saving("forget") { a.forget(old.cacheKey) } }
            a.picks.add(p)
            a.picks.setPoint(p, point)
            offer.src?.let { src ->
                if (p.source == Sources.GALLERY) saving("gallery") { a.gallery?.put(src) }
                saving("pick") { a.store(p, src) }
            }
        }
        saving("picks") { a.picks.save() }
        pruned()
        log("photo pick ${p.name} ${p.kind} ${p.source}")
        synchronized(lock) { if (offering === o) offering = null }
        again()
        return true
    }

    fun undoPick(key: String, at: Long) {
        val a = art
        val p = a.picks.list().firstOrNull { it.key == key && it.at == at } ?: return
        a.picks.remove(p)
        saving("cache") { a.forget(p.cacheKey) }
        saving("picks") { a.picks.save() }
        pruned()
        log("photo undo pick ${p.name}")
        again()
    }

    fun tryAgain(key: String, at: Long) {
        val a = art
        val p = a.picks.list().firstOrNull { it.key == key && it.at == at } ?: return
        a.picks.retry(p)
        saving("picks") { a.picks.save() }
        log("photo pick try again ${p.name}")
        again()
    }

    private fun pruned() {
        art.pruneGallery()?.takeIf { it > 0 }?.let { log("photo gallery pruned $it") }
    }

    fun credits(): List<PhotoCredit> =
        art.credits().mapNotNull { e -> e.credit?.let { c -> PhotoCredit(e.name, Sources.label(e.source), c.author, c.license, c.page) } }

    fun source(id: String): String = keyOf(id)?.let { (key, _) -> art.cache.hit(key)?.source }?.let { Sources.label(it) }.orEmpty()

    fun want(artists: List<Want>) {
        val list = artists.filter { it.name.trim().lowercase() !in PLACEHOLDERS }
        if (list.isEmpty()) return
        synchronized(lock) {
            asked = list
            if (list == running?.list || list == finished) return
            start(list)
        }
    }

    fun shown(w: Want) {
        val list = listOf(w)
        synchronized(lock) {
            onScreen = w
            if (!due || running != null || list == upgraded) return
            start(list)
        }
    }

    fun onUnmetered() {
        val w = synchronized(lock) {
            upgraded = null
            onScreen
        } ?: return
        shown(w)
    }

    fun retry() {
        synchronized(lock) {
            val list = asked ?: return
            if (list != running?.list && list != finished) start(list)
        }
    }

    fun stop() {
        synchronized(lock) {
            running?.http?.cancel()
            running = null
            asked = null
            for (b in open.values) b.run.cancel()
            open.clear()
            offering?.run?.cancel()
            offering = null
        }
    }

    fun window(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val grown = synchronized(lock) {
            val now = Targets.grow(phone, Targets.phone(w, h))
            if (now == phone) return
            phone = now
            due = true
            upgraded = null
            now
        }
        keepTarget(grown.toString())
    }

    fun render(id: String, w: Int, h: Int, cut: () -> Boolean): ArtScale.Shot {
        val (key, at) = keyOf(id) ?: return ArtScale.Shot(PhotoRes.None)
        return try {
            val a = art
            val e = a.cache.hit(key)
            val bytes = if (e != null && e.at == at) a.cache.source(key) else null
            if (bytes == null) return ArtScale.Shot(PhotoRes.Stale)
            if (cut()) return ArtScale.Shot(PhotoRes.Cut)
            val bounds = a.codec.bounds(bytes) ?: return ArtScale.Shot(PhotoRes.Undecodable)
            val p = a.codec.decode(bytes, Backdrop.side(bounds, Size(w, h), SIDE_FLOOR, SIDE_CAP)) ?: return ArtScale.Shot(PhotoRes.Undecodable)
            try {
                val point = e?.takeIf { a.picked(it) }?.let { a.picks.byCache(it.key) }?.let { a.picks.point(it) }
                val rect = Crop.rect(p.w, p.h, w, h, p.face()?.second, point)
                if (cut()) return ArtScale.Shot(PhotoRes.Cut)
                ArtScale.Shot(PhotoRes.Ok, p.jpeg(rect, w, h, QUALITY))
            } finally {
                p.release()
            }
        } catch (e: IOException) {
            ArtScale.Shot(PhotoRes.Io, error = e)
        } catch (e: RuntimeException) {
            ArtScale.Shot(PhotoRes.Error, error = e)
        } catch (e: OutOfMemoryError) {
            ArtScale.Shot(PhotoRes.Error, error = e)
        }
    }

    private fun keyOf(id: String): Pair<String, Long>? {
        if (!id.startsWith(FETCHED)) return null
        val rest = id.removePrefix(FETCHED)
        val at = rest.substringAfterLast(' ', "").toLongOrNull() ?: return null
        return rest.substringBeforeLast(' ') to at
    }

    private fun start(list: List<Want>) {
        running?.http?.cancel()
        running = null
        if (!fetching()) {
            log("photo fetch not offered")
            return
        }
        if (!online()) {
            log("photo fetch offline")
            return
        }
        val r = Run(list)
        running = r
        try {
            exec.execute { go(r) }
        } catch (e: RejectedExecutionException) {
            running = null
            log("photo fetch stopped: $e")
        }
    }

    private fun go(r: Run) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        val done = r.http.on {
            scan()
            fetch(r) && upgrade(r)
        }
        synchronized(lock) {
            if (running === r) {
                if (done) finished = r.list
                running = null
            }
        }
    }

    private fun scan() {
        try {
            art.scanPlaceholders().takeIf { it > 0 }?.let { log("photo placeholders dropped $it") }
            if (prefs.getBoolean(BARE_SCAN, false)) return
            val n = art.scanBare() ?: return log("photo bare scan skipped")
            prefs.edit().putBoolean(BARE_SCAN, true).apply()
            log("photo bare scan dropped $n")
        } catch (e: IOException) {
            log("photo scan: $e")
        }
    }

    private fun fetch(r: Run): Boolean {
        var failed = false
        for (a in r.list) {
            if (r.http.cancelled) break
            if (art.cachedEntry(a.name, a.mbid) != null) return true
            if (space() < SRC_MAX_BYTES) {
                log("photo fetch ${a.name}: storage low")
                failed = true
                continue
            }
            log("photo fetch ${a.name}")
            try {
                val got = art.get(a.name, a.mbid, FETCH_W, FETCH_H)
                if (got != null) {
                    log("photo fetched ${a.name} ${got.source}")
                    onLanded()
                    return true
                }
                log("photo fetch miss ${a.name}")
            } catch (e: IOException) {
                if (!r.http.cancelled) log("photo fetch ${a.name}: $e")
                failed = true
            } catch (e: RuntimeException) {
                log("photo fetch ${a.name}: $e")
            } catch (e: OutOfMemoryError) {
                log("photo fetch ${a.name}: $e")
            }
        }
        if (r.http.cancelled) {
            log("photo fetch cancelled")
            return false
        }
        return !failed
    }

    private fun upgrade(r: Run): Boolean {
        if (!due) return true
        if (unmetered()) {
            for (a in r.list) {
                if (r.http.cancelled) return false
                val e = art.cachedEntry(a.name, a.mbid)?.takeIf { art.upgradable(it) } ?: continue
                log("photo upgrade ${a.name}")
                try {
                    if (art.upgrade(e, FETCH_W, FETCH_H).replaced) {
                        log("photo upgraded ${a.name}")
                        onLanded()
                    }
                } catch (x: IOException) {
                    if (!r.http.cancelled) log("photo upgrade ${a.name}: $x")
                    return false
                } catch (x: RuntimeException) {
                    log("photo upgrade ${a.name}: $x")
                }
            }
        }
        synchronized(lock) { upgraded = r.list }
        return true
    }

    companion object {
        const val FETCHED = "fetch "
        const val BARE_SCAN = "bareScan"
        private const val SOURCE_ORDER = "order"
        private const val FANART_KEY = "fanartKey"
        const val BLOCKED = "image blocked"
        const val MARKED = "marked wrong artist"
        const val CHANGED = "photo changed"
        const val NOT_OFFERED = "wrong artist not offered"
        private const val WRONG_ARTIST = "wrong artist"
        private const val NO_IMAGE = "no image"
        private const val ART = "art"
        private const val BLOCKS = "artblock.tsv"
        private const val PICKS = "artpick.tsv"
        private const val CROPS = "artcrop.tsv"
        private const val GALLERY = "pickimg"
        private const val BROWSE_THREAD = "fp-browse"
        private const val BROWSES = 2
        private const val SEARCH_UNAVAILABLE = "search unavailable"
        private val STAGED = Regex("[0-9]+\\.jpg")
        private val SECRET = Regex("(api_key|key|token|secret)=[^&]*")
        private const val SECRET_SHOWN = "$1=x"
        private const val SRC_MAX_BYTES = 4L shl 20
        val PLACEHOLDERS = setOf("unknown artist", "null", "various artists")
        private const val FETCH_W = 360
        private const val FETCH_H = 480
        private const val SIDE_FLOOR = 2048
        private const val SIDE_CAP = 4096
        private const val QUALITY = 90
        private const val CRC_DIGITS = 8
        private const val HEX = 16
    }
}
