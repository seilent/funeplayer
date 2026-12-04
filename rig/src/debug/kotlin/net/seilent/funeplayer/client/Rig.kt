package net.seilent.funeplayer.client

import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.DeadObjectException
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.os.RemoteException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.Page
import net.seilent.funeplayer.engine.ArtFile
import net.seilent.funeplayer.engine.FakeNative
import net.seilent.funeplayer.engine.FuneEngine
import net.seilent.funeplayer.engine.LibraryProvider
import net.seilent.funeplayer.engine.Native
import net.seilent.funeplayer.engine.NativeEvent
import net.seilent.funekit.fake.Fake
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.wire.Answer
import net.seilent.funeplayer.wire.ArtUse
import net.seilent.funeplayer.wire.Call
import net.seilent.funeplayer.wire.Fault
import net.seilent.funeplayer.wire.Item
import net.seilent.funeplayer.wire.Query
import net.seilent.funeplayer.wire.Reply
import net.seilent.funeplayer.wire.Wire
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

class Remote(private val real: IBinder) : IBinder {
    private val watchers = CopyOnWriteArrayList<IBinder.DeathRecipient>()
    val calls = AtomicInteger()

    @Volatile
    var dead = false

    @Volatile
    var frozen = false

    @Volatile
    var frozenDead = false

    fun die() {
        dead = true
        for (w in watchers) w.binderDied()
    }

    override fun getInterfaceDescriptor(): String? = real.interfaceDescriptor

    override fun pingBinder() = !dead

    override fun isBinderAlive() = !dead

    override fun queryLocalInterface(descriptor: String): IInterface? = null

    override fun dump(fd: FileDescriptor, args: Array<out String>?) = Unit

    override fun dumpAsync(fd: FileDescriptor, args: Array<out String>?) = Unit

    override fun transact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        calls.incrementAndGet()
        if (dead) throw DeadObjectException()
        if (frozen) throw RemoteException()
        if (frozenDead) throw DeadObjectException()
        return real.transact(code, data, reply, flags)
    }

    override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) {
        if (dead) throw DeadObjectException()
        watchers += recipient
    }

    override fun unlinkToDeath(recipient: IBinder.DeathRecipient, flags: Int) = watchers.remove(recipient)
}

class Counted(private val inner: CoroutineDispatcher) : CoroutineDispatcher() {
    val dispatches = AtomicInteger()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        dispatches.incrementAndGet()
        inner.dispatch(context, block)
    }
}

class Side(val fake: Fake, val native: FakeNative, val engine: FuneEngine, val remote: Remote, val life: CompletableJob, val cold: ColdNative? = null) {
    fun die() {
        life.cancel()
        remote.die()
    }
}

class ColdNative(private val inner: FakeNative) : Native by inner {
    private var sink: (NativeEvent) -> Unit = {}

    @Volatile
    var loaded = false
        private set

    override fun listen(sink: (NativeEvent) -> Unit) {
        this.sink = sink
        inner.listen { e -> sink(if (e is NativeEvent.Change) NativeEvent.Change(cool(e.item)) else e) }
    }

    override fun items(): List<Item> = inner.items().map(::cool)

    override fun post(id: Long, call: Call) {
        if (loaded || !resolves(call)) inner.post(id, call) else sink(NativeEvent.Done(id, Reply.Failed(Fault.Busy, LOADING)))
    }

    override fun query(generation: Long, query: Query): Answer = if (loaded) inner.query(generation, query) else empty(generation, query)

    override fun art(generation: Long, ref: ArtRef, maxSide: Int): ArtFile? = if (loaded) inner.art(generation, ref, maxSide) else null

    fun load() {
        loaded = true
        for (i in inner.items()) if (i is Item.Generation) sink(NativeEvent.Change(i))
    }

    private fun cool(i: Item): Item = if (i is Item.Generation) i.copy(ready = loaded) else i

    private fun resolves(c: Call): Boolean =
        c is Call.Play || c is Call.PlayListing || c is Call.Enqueue || c is Call.EnqueueListing || c is Call.PlayNext ||
            c is Call.PlayNextListing || c is Call.ToggleFavorite || c is Call.Pin || c is Call.Unpin || c is Call.CreatePlaylist ||
            c is Call.PlaylistAdd || c is Call.PlaylistRemove || c is Call.PlaylistMove || c is Call.FavoritesAdd ||
            c is Call.FavoritesRemove || c is Call.FavoritesMove || c is Call.Delete

    private fun empty(generation: Long, q: Query): Answer = when (q) {
        is Query.Rows -> Answer.Paged(Page(generation, q.offset, 0, emptyList(), 0))
        is Query.Jump -> Answer.Paged(Page(generation, 0, 0, emptyList(), 0))
        is Query.Sections -> Answer.Bytes(ByteArray(0))
        is Query.IndexOf -> Answer.Index(null)
        is Query.Info -> Answer.Info(null)
        is Query.Ids -> Answer.Ids(null)
        is Query.Pinned, is Query.Favorite, is Query.Deleting -> Answer.Flag(false)
        is Query.ArtOf -> Answer.Art(null)
        is Query.Offset -> Answer.Number(0)
        is Query.LyricText -> Answer.Text(null)
        is Query.Photo, is Query.PhotoOf -> Answer.Photo(null)
        is Query.Credits -> Answer.Credits(0, 0, emptyList())
        is Query.DeleteOffer -> Answer.Offer(null)
        Query.ArtLists -> Answer.ArtLists(emptyList(), emptyList())
        Query.ArtUsage -> Answer.ArtUsage(ArtUse(0, 0), emptyMap())
        is Query.Browse -> Answer.Browse(emptyList(), emptyList(), true)
        is Query.PickFor -> Answer.PickFor(emptyList(), emptyList())
    }

    private companion object {
        const val LOADING = "library loading"
    }
}

class Front : ContentProvider() {
    val library = LibraryProvider()

    @Volatile
    var empties = 0

    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, queryArgs: Bundle?, cancellationSignal: CancellationSignal?): Cursor {
        if (empties > 0) {
            empties--
            return MatrixCursor(arrayOf(Wire.ANSWER))
        }
        return library.query(uri, projection, queryArgs, cancellationSignal)
    }

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? = library.openAssetFile(uri, mode)

    override fun openAssetFile(uri: Uri, mode: String, signal: CancellationSignal?): AssetFileDescriptor? = library.openAssetFile(uri, mode, signal)

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}

class Rig(val client: FuneClient, val front: Front, val io: Counted, val listeners: List<Remote>) {
    val provider: LibraryProvider get() = front.library
}

val app get() = RuntimeEnvironment.getApplication()

val service get() = ComponentName(app, Wire.SERVICE)

const val AUTHORITY = "net.seilent.funeplayer.client.rig"
const val LEASE = 5_000L
const val MILLI = 1_000_000L

fun TestScope.clock(): () -> Long = { testScheduler.currentTime * MILLI }

@OptIn(ExperimentalCoroutinesApi::class)
fun TestScope.startPlayer(set: FakeSet, start: Long, latencyMs: Long = 0, wrap: (FakeNative) -> Native = { it }): Side {
    val life = Job(backgroundScope.coroutineContext[Job])
    val scope = CoroutineScope(backgroundScope.coroutineContext + life)
    val fake = Fake(scope, clock(), set, latencyMs, LEASE, eqCap = EQ_CAP)
    val native = FakeNative(fake, scope, app.cacheDir)
    val run = StandardTestDispatcher(testScheduler)
    val engine = FuneEngine(wrap(native), scope, clock(), run, run, LEASE, start)
    return Side(fake, native, engine, Remote(engine.binder), life)
}

fun TestScope.startCold(set: FakeSet, start: Long, latencyMs: Long = 0): Side {
    var cold: ColdNative? = null
    val s = startPlayer(set, start, latencyMs) { ColdNative(it).also { c -> cold = c } }
    return Side(s.fake, s.native, s.engine, s.remote, s.life, cold)
}

@OptIn(ExperimentalCoroutinesApi::class)
fun TestScope.client(rescan: Boolean = false, dispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler)): Rig {
    val front = Robolectric.setupContentProvider(Front::class.java, AUTHORITY)
    shadowOf(app).setBindServiceCallsOnServiceConnectedDirectly(false)
    val listeners = CopyOnWriteArrayList<Remote>()
    val io = Counted(dispatcher)
    val client = FuneClient(app, io, AUTHORITY, rescan, clock()) { b -> Remote(b).also { listeners += it } }
    client.bind()
    runCurrent()
    return Rig(client, front, io, listeners)
}

@OptIn(ExperimentalCoroutinesApi::class)
fun TestScope.connect(rig: Rig, engine: FuneEngine, remote: Remote) {
    rig.provider.engine = engine
    rig.client.connection.onServiceConnected(service, remote)
    runCurrent()
}

fun TestScope.connect(rig: Rig, side: Side) = connect(rig, side.engine, side.remote)

fun TestScope.connect(side: Side): Rig = client().also { connect(it, side) }

fun TestScope.connect(engine: FuneEngine, remote: Remote): Rig = client().also { connect(it, engine, remote) }

fun trackOf(fake: Fake, title: String): Long = runBlocking {
    fake.library.view().page(Listing.Search(title, Kind.Song), 0, Int.MAX_VALUE).rows.firstOrNull { it.title == title }?.id ?: -1
}

fun pngSide(bytes: ByteArray): Int {
    val b = ByteBuffer.wrap(bytes)
    return minOf(b.getInt(PNG_WIDTH), b.getInt(PNG_HEIGHT))
}

private const val PNG_WIDTH = 16
private const val PNG_HEIGHT = 20
private const val EQ_CAP = 3
