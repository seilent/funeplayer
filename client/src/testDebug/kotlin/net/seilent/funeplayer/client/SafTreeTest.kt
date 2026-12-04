package net.seilent.funeplayer.client

import android.Manifest
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import net.seilent.funeplayer.engine.SafAccess
import net.seilent.funeplayer.engine.SafErr
import net.seilent.funeplayer.engine.SafTree
import net.seilent.funeplayer.engine.SafVolume
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.StorageVolumeBuilder
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class TreeProvider : DocumentsProvider() {
    class Node(val parent: String?, val name: String, val dir: Boolean, val bytes: ByteArray = ByteArray(0))

    val nodes = LinkedHashMap<String, Node>()
    val broken = HashSet<String>()
    val calls = AtomicInteger()
    val opened = CopyOnWriteArrayList<ParcelFileDescriptor>()

    val locked = HashSet<String>()
    val refused = HashSet<String>()
    val deletes = AtomicInteger()

    @Volatile
    var hold: CountDownLatch? = null

    @Volatile
    var holdDelete: CountDownLatch? = null

    override fun onCreate() = true

    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(projection ?: arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID))

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: COLUMNS).also { row(it, documentId) }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        calls.incrementAndGet()
        hold?.await(WAIT_S, TimeUnit.SECONDS)
        check(parentDocumentId !in broken) { "provider io" }
        node(parentDocumentId)
        val c = MatrixCursor(projection ?: COLUMNS)
        for ((id, n) in nodes) if (n.parent == parentDocumentId) row(c, id)
        return c
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        calls.incrementAndGet()
        hold?.await(WAIT_S, TimeUnit.SECONDS)
        val n = node(documentId)
        val f = File(checkNotNull(context).cacheDir, "tree-${nodes.keys.indexOf(documentId)}")
        f.writeBytes(n.bytes)
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).also { opened += it }
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String) = documentId.startsWith("$parentDocumentId/")

    override fun deleteDocument(documentId: String) {
        deletes.incrementAndGet()
        holdDelete?.await(WAIT_S, TimeUnit.SECONDS)
        if (locked.any { documentId == it || documentId.startsWith("$it/") }) throw SecurityException("no write grant: $documentId")
        if (documentId in refused) throw IOException("delete refused: $documentId")
        node(documentId)
        nodes.remove(documentId)
    }

    private fun node(id: String) = nodes[id] ?: throw FileNotFoundException(id)

    private fun row(c: MatrixCursor, id: String) {
        val n = node(id)
        c.addRow(
            c.columnNames.map {
                when (it) {
                    Document.COLUMN_DOCUMENT_ID -> id
                    Document.COLUMN_DISPLAY_NAME -> n.name
                    Document.COLUMN_MIME_TYPE -> if (n.dir) Document.MIME_TYPE_DIR else "audio/flac"
                    Document.COLUMN_SIZE -> if (n.dir) null else n.bytes.size.toLong()
                    Document.COLUMN_LAST_MODIFIED -> MODIFIED
                    else -> null
                }
            },
        )
    }

    companion object {
        const val MODIFIED = 1_700_000_000_123L
        const val WAIT_S = 5L
        private val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
        )
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SafTreeTest {
    private lateinit var provider: TreeProvider
    private lateinit var dir: File
    private val tree = DocumentsContract.buildTreeDocumentUri(EXTERNAL, "$VOLUME:Music")
    private var mounted = true
    private var readOnly = false
    private val volumes = { listOf(SafVolume(null, true, true, false), SafVolume(VOLUME, false, mounted, readOnly)) }

    @Before
    fun setUp() {
        val info = ProviderInfo().apply {
            authority = EXTERNAL
            exported = true
            grantUriPermissions = true
            readPermission = Manifest.permission.MANAGE_DOCUMENTS
            writePermission = Manifest.permission.MANAGE_DOCUMENTS
        }
        provider = Robolectric.buildContentProvider(TreeProvider::class.java).create(info).get()
        provider.nodes["$VOLUME:Music"] = TreeProvider.Node(null, "Music", true)
        provider.nodes["$VOLUME:Music/a"] = TreeProvider.Node("$VOLUME:Music", "a", true)
        provider.nodes["$VOLUME:Music/a/1.flac"] = TreeProvider.Node("$VOLUME:Music/a", "1.flac", false, BYTES)
        provider.nodes["primary:Music"] = TreeProvider.Node(null, "Music", true)
        provider.nodes["primary:Music/2.flac"] = TreeProvider.Node("primary:Music", "2.flac", false, BYTES)
        dir = File(app.filesDir, "saf").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        provider.hold?.countDown()
        provider.holdDelete?.countDown()
        dir.deleteRecursively()
    }

    private fun saf(bound: Long = SafTree.BOUND_MS, cap: Long = SafTree.DELETE_CAP_MS) = SafTree(app, dir, bound, cap, volumes)

    private fun writable(t: Uri = tree) = app.contentResolver.takePersistableUriPermission(t, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)

    private fun asked(n: Int) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(TreeProvider.WAIT_S)
        while (provider.deletes.get() < n && System.nanoTime() < until) Thread.sleep(5)
        assertEquals("premise: the provider was asked $n deletes", n, provider.deletes.get())
    }

    private fun held(saf: SafTree, root: Int): Pair<Thread, AtomicReference<SafErr>> {
        provider.holdDelete = CountDownLatch(1)
        val n = provider.deletes.get()
        val got = AtomicReference<SafErr>()
        val t = Thread { got.set(saf.delete(root, FILE)) }
        t.start()
        asked(n + 1)
        return t to got
    }

    @Test
    fun aDeleteRemovesTheDocumentAndAMissingOneIsGone() {
        writable()
        val saf = saf()
        val id = saf.add(tree)
        assertEquals(SafErr.Ok, saf.delete(id, FILE))
        assertNull(provider.nodes[FILE])
        assertEquals(SafErr.Gone, saf.delete(id, FILE))
        assertEquals(SafErr.Gone, saf.delete(id + 1, FILE))
    }

    @Test
    fun aDeleteWithNoWriteGrantIsRevoked() {
        val saf = saf()
        val id = saf.add(tree)
        provider.locked += "$VOLUME:Music"
        assertEquals(SafErr.Revoked, saf.delete(id, FILE))
        assertTrue(provider.nodes.containsKey(FILE))
    }

    @Test
    fun aDeleteThatAnswersFalseIsIo() {
        writable()
        val saf = saf()
        val id = saf.add(tree)
        provider.refused += FILE
        assertEquals(SafErr.Io, saf.delete(id, FILE))
        assertTrue(provider.nodes.containsKey(FILE))
    }

    @Test
    fun aSlowDeleteMarksNoAuthority() {
        writable()
        val saf = saf(BOUND)
        val id = saf.add(tree)
        val t0 = System.nanoTime()
        val (t, got) = held(saf, id)
        while (System.nanoTime() - t0 < TimeUnit.MILLISECONDS.toNanos(BOUND * 2)) Thread.sleep(5)
        assertTrue("premise: the delete is held past the bound", t.isAlive)
        assertEquals(SafErr.Ok, saf.children(id, "$VOLUME:Music").err)
        provider.holdDelete?.countDown()
        t.join(TimeUnit.SECONDS.toMillis(TreeProvider.WAIT_S))
        assertEquals(SafErr.Ok, got.get())
    }

    @Test
    fun anEjectAnswersAWaitingDelete() {
        writable()
        val saf = saf()
        val id = saf.add(tree)
        val (t, got) = held(saf, id)
        val t0 = System.nanoTime()
        saf.eject(VOLUME.lowercase())
        saf.cancel(VOLUME.lowercase())
        t.join(SafTree.BOUND_MS)
        assertTrue(System.nanoTime() - t0 < TimeUnit.MILLISECONDS.toNanos(SafTree.BOUND_MS / 2))
        assertEquals(SafErr.Unmounted, got.get())
    }

    @Test
    fun releaseAnswersAWaitingDelete() {
        writable()
        val saf = saf()
        val id = saf.add(tree)
        val (t, got) = held(saf, id)
        val t0 = System.nanoTime()
        saf.release()
        t.join(SafTree.BOUND_MS)
        assertTrue(System.nanoTime() - t0 < TimeUnit.MILLISECONDS.toNanos(SafTree.BOUND_MS / 2))
        assertEquals(SafErr.Timeout, got.get())
    }

    @Test
    fun aDeleteAfterReleaseAnswersAtOnce() {
        writable()
        val saf = saf()
        val id = saf.add(tree)
        saf.release()
        assertEquals(SafErr.Timeout, saf.delete(id, FILE))
        assertEquals(0, provider.deletes.get())
        assertTrue(provider.nodes.containsKey(FILE))
        assertEquals(SafErr.Ok, saf.children(id, "$VOLUME:Music").err)
    }

    @Test
    fun aDeleteOnAMarkedAuthorityAnswersAtOnce() {
        writable()
        val saf = saf(BOUND)
        val id = saf.add(tree)
        val held = CountDownLatch(1)
        provider.hold = held
        assertEquals(SafErr.Timeout, saf.open(id, FILE).err)
        val t0 = System.nanoTime()
        assertEquals(SafErr.Timeout, saf.delete(id, FILE))
        assertTrue(System.nanoTime() - t0 < TimeUnit.MILLISECONDS.toNanos(BOUND))
        assertEquals(0, provider.deletes.get())
        held.countDown()
    }

    @Test
    fun aDeletePastTheCapIsTimeoutAndMarksNothing() {
        writable()
        val saf = saf(BOUND, CAP)
        val id = saf.add(tree)
        val (t, got) = held(saf, id)
        t.join(TimeUnit.SECONDS.toMillis(TreeProvider.WAIT_S))
        assertEquals("the delete answers at its cap", SafErr.Timeout, got.get())
        assertEquals(SafErr.Ok, saf.children(id, "$VOLUME:Music").err)
        provider.holdDelete?.countDown()
    }

    @Test
    fun accessReadsTheWriteGrantAndAReadOnlyVolume() {
        val saf = saf()
        val id = saf.add(tree)
        assertEquals(SafAccess.NoGrant, saf.access(id))
        writable()
        assertEquals(SafAccess.Write, saf.access(id))
        readOnly = true
        assertEquals(SafAccess.ReadOnly, saf.access(id))
        val other = DocumentsContract.buildTreeDocumentUri("net.seilent.funeplayer.none", "t")
        writable(other)
        assertEquals(SafAccess.Write, saf.access(saf.add(other)))
        assertEquals(SafAccess.NoGrant, saf.access(id + 10))
    }

    @Test
    fun refreshKeepsTheWriteGrants() {
        writable()
        val saf = saf()
        val id = saf.add(tree)
        assertEquals(SafAccess.Write, saf.access(id))
        assertTrue(app.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission && it.isWritePermission })
        assertEquals(SafAccess.Write, saf().access(id))
    }

    @Test
    fun aTreeTakesItsPersistedGrantAndRootIdsAreNeverReused() {
        val saf = saf()
        val other = DocumentsContract.buildTreeDocumentUri(EXTERNAL, "$VOLUME:Other")
        assertEquals(0, saf.add(tree))
        assertEquals(1, saf.add(other))
        assertEquals(0, saf.add(tree))
        assertTrue(app.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission })
        assertTrue(saf.remove(1))
        assertTrue(app.contentResolver.persistedUriPermissions.none { it.uri == other })
        assertEquals(2, saf.add(other))
        val again = saf()
        assertEquals(listOf(0, 2), again.list().map { it.id })
        assertEquals(listOf(tree, other), again.list().map { it.uri })
        assertEquals(3, again.add(DocumentsContract.buildTreeDocumentUri(EXTERNAL, "$VOLUME:Third")))
    }

    @Test
    fun removeReleasesTheFlagsItHolds() {
        val saf = saf()
        val other = DocumentsContract.buildTreeDocumentUri(EXTERNAL, "$VOLUME:Other")
        app.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val id = saf.add(tree)
        val read = saf.add(other)
        assertTrue("premise: the tree holds write", app.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission && it.isWritePermission })
        assertTrue(saf.remove(id))
        assertTrue(app.contentResolver.persistedUriPermissions.none { it.uri == tree })
        assertTrue(saf.remove(read))
        assertTrue(app.contentResolver.persistedUriPermissions.none { it.uri == other })
    }

    @Test
    fun aTreeAddedAgainAfterItsGrantWentTakesTheGrantBack() {
        val saf = saf()
        val id = saf.add(tree)
        app.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(SafErr.Revoked, saf.state(id, true).err)
        assertEquals(id, saf.add(tree))
        assertEquals(SafErr.Ok, saf.state(id, true).err)
        assertEquals(SafErr.Ok, saf.state(id, false).err)
    }

    @Test
    fun aRootIsOkWhileItsGrantIsHeldAndItsVolumeMounted() {
        val saf = saf()
        val id = saf.add(tree)
        val s = saf.state(id, false)
        assertEquals(SafErr.Ok, s.err)
        assertEquals("$VOLUME:Music", s.tree)
        assertEquals(SafErr.Gone, saf.state(id + 1, false).err)
        mounted = false
        assertEquals(SafErr.Ok, saf.state(id, false).err)
        assertEquals(SafErr.Unmounted, saf.state(id, true).err)
        mounted = true
        app.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(SafErr.Revoked, saf.state(id, true).err)
        saf.roots()
        assertEquals(SafErr.Revoked, saf.state(id, false).err)
    }

    @Test
    fun childrenComeWithTheirCursorColumns() {
        val saf = saf()
        val id = saf.add(tree)
        val top = saf.children(id, "$VOLUME:Music")
        assertEquals(SafErr.Ok, top.err)
        assertEquals(listOf("a"), top.docs.map { it.name })
        assertEquals(Document.MIME_TYPE_DIR, top.docs[0].mime)
        assertEquals(-1L, top.docs[0].size)
        val a = saf.children(id, top.docs[0].id)
        assertEquals(SafErr.Ok, a.err)
        val f = a.docs.single()
        assertEquals("$VOLUME:Music/a/1.flac", f.id)
        assertEquals("1.flac", f.name)
        assertEquals(BYTES.size.toLong(), f.size)
        assertEquals(TreeProvider.MODIFIED, f.modifiedMs)
        assertEquals(SafErr.Ok, saf.doc(id, "$VOLUME:Music").err)
        assertEquals("Music", saf.doc(id, "$VOLUME:Music").docs.single().name)
    }

    @Test
    fun aRemovedDocumentIsGoneAndAProviderFailureIsIo() {
        val saf = saf()
        val id = saf.add(tree)
        provider.nodes.remove("$VOLUME:Music/a/1.flac")
        provider.nodes.remove("$VOLUME:Music/a")
        assertEquals(SafErr.Gone, saf.children(id, "$VOLUME:Music/a").err)
        assertEquals(SafErr.Gone, saf.doc(id, "$VOLUME:Music/a").err)
        assertEquals(SafErr.Gone, saf.open(id, "$VOLUME:Music/a/1.flac").err)
        provider.broken += "$VOLUME:Music"
        assertEquals(SafErr.Io, saf.children(id, "$VOLUME:Music").err)
    }

    @Test
    fun anOpenGivesTheFileAndACallPastTheBoundIsTimeout() {
        val saf = saf(BOUND)
        val id = saf.add(tree)
        val open = saf.open(id, "$VOLUME:Music/a/1.flac")
        assertEquals(SafErr.Ok, open.err)
        val fd = checkNotNull(open.fd)
        assertArrayEquals(BYTES, FileInputStream(fd.fileDescriptor).use { it.readBytes() })
        fd.close()
        provider.hold = CountDownLatch(1)
        val slow = saf.open(id, "$VOLUME:Music/a/1.flac")
        assertEquals(SafErr.Timeout, slow.err)
        assertNull(slow.fd)
        val calls = provider.calls.get()
        val t0 = System.nanoTime()
        assertEquals(SafErr.Timeout, saf.children(id, "$VOLUME:Music").err)
        assertEquals(SafErr.Timeout, saf.open(id, "$VOLUME:Music/a/1.flac").err)
        assertTrue(System.nanoTime() - t0 < TimeUnit.MILLISECONDS.toNanos(BOUND))
        assertEquals(calls, provider.calls.get())
        provider.hold?.countDown()
        provider.hold = null
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(TreeProvider.WAIT_S)
        var list = saf.children(id, "$VOLUME:Music")
        while (list.err == SafErr.Timeout && System.nanoTime() < end) {
            Thread.sleep(10)
            list = saf.children(id, "$VOLUME:Music")
        }
        assertEquals(SafErr.Ok, list.err)
        val late = provider.opened.last()
        assertTrue(runCatching { late.fd }.isFailure)
    }

    @Test
    fun aTreeOfAProviderThatIsNotThereIsUnmounted() {
        val saf = saf()
        val id = saf.add(DocumentsContract.buildTreeDocumentUri("net.seilent.funeplayer.none", "t"))
        assertEquals(SafErr.Ok, saf.state(id, true).err)
        assertEquals(SafErr.Unmounted, saf.children(id, "t").err)
        assertEquals(SafErr.Unmounted, saf.open(id, "t").err)
    }

    @Test
    fun anEjectCancelsTheCallsOnItsVolumeAndItsRootsReadUnmountedUntilTheMount() {
        val saf = saf()
        val card = saf.add(tree)
        val inside = saf.add(INTERNAL)
        val held = CountDownLatch(1)
        provider.hold = held
        val got = AtomicReference<SafErr>()
        val t = Thread { got.set(saf.children(card, "$VOLUME:Music").err) }
        t.start()
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(TreeProvider.WAIT_S)
        while (provider.calls.get() == 0 && System.nanoTime() < until) Thread.sleep(5)
        provider.hold = null
        val t0 = System.nanoTime()
        assertArrayEquals(intArrayOf(card), saf.eject(VOLUME.lowercase()))
        saf.cancel(VOLUME.lowercase())
        t.join(SafTree.BOUND_MS)
        assertTrue(System.nanoTime() - t0 < TimeUnit.MILLISECONDS.toNanos(SafTree.BOUND_MS / 2))
        assertEquals(SafErr.Unmounted, got.get())
        assertEquals(SafErr.Unmounted, saf.state(card, false).err)
        assertEquals(SafErr.Unmounted, saf.state(card, true).err)
        val calls = provider.calls.get()
        assertEquals(SafErr.Unmounted, saf.children(card, "$VOLUME:Music").err)
        assertEquals(SafErr.Unmounted, saf.open(card, "$VOLUME:Music/a/1.flac").err)
        assertEquals(calls, provider.calls.get())
        assertEquals(SafErr.Ok, saf.state(inside, true).err)
        assertEquals(listOf("2.flac"), saf.children(inside, "primary:Music").docs.map { it.name })
        held.countDown()
        assertArrayEquals(intArrayOf(card), saf.mount(VOLUME.lowercase()))
        assertEquals(SafErr.Ok, saf.state(card, false).err)
        assertEquals(listOf("a"), saf.children(card, "$VOLUME:Music").docs.map { it.name })
    }

    @Test
    fun aTimedOutCallOnAnEjectedVolumeNoLongerHoldsItsAuthority() {
        val saf = saf(BOUND)
        val card = saf.add(tree)
        val inside = saf.add(INTERNAL)
        val held = CountDownLatch(1)
        provider.hold = held
        assertEquals(SafErr.Timeout, saf.open(card, "$VOLUME:Music/a/1.flac").err)
        provider.hold = null
        assertEquals(SafErr.Timeout, saf.children(inside, "primary:Music").err)
        assertArrayEquals(intArrayOf(card), saf.eject(VOLUME.lowercase()))
        saf.cancel(VOLUME.lowercase())
        assertEquals(SafErr.Ok, saf.children(inside, "primary:Music").err)
        held.countDown()
    }

    @Test
    fun anOpenCancelledByAnEjectClosesItsLateDescriptor() {
        val saf = saf()
        val card = saf.add(tree)
        val held = CountDownLatch(1)
        provider.hold = held
        val got = AtomicReference<SafErr>()
        val t = Thread { got.set(saf.open(card, "$VOLUME:Music/a/1.flac").err) }
        t.start()
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(TreeProvider.WAIT_S)
        while (provider.calls.get() == 0 && System.nanoTime() < until) Thread.sleep(5)
        saf.eject(VOLUME.lowercase())
        saf.cancel(VOLUME.lowercase())
        t.join(SafTree.BOUND_MS)
        assertEquals(SafErr.Unmounted, got.get())
        held.countDown()
        while (provider.opened.isEmpty() && System.nanoTime() < until) Thread.sleep(5)
        val late = provider.opened.single()
        while (runCatching { late.fd }.isSuccess && System.nanoTime() < until) Thread.sleep(5)
        assertTrue(runCatching { late.fd }.isFailure)
    }

    @Test
    fun theVolumeOfABroadcastComesFromItsStorageVolumeBeforeItsPath() {
        val card = StorageVolumeBuilder("public:8,1", File("/storage/$VOLUME"), "card", Process.myUserHandle(), Environment.MEDIA_EJECTING)
            .setFsUuid(VOLUME)
            .setIsPrimary(false)
            .build()
        val eject = Intent(Intent.ACTION_MEDIA_EJECT, Uri.parse("file:///storage/OTHER-0000")).putExtra(StorageVolume.EXTRA_STORAGE_VOLUME, card)
        assertEquals(VOLUME.lowercase(), SafTree.volumeOf(eject))
        val inside = StorageVolumeBuilder("emulated;0", Environment.getExternalStorageDirectory(), "inside", Process.myUserHandle(), Environment.MEDIA_MOUNTED)
            .setIsPrimary(true)
            .build()
        val mount = Intent(Intent.ACTION_MEDIA_MOUNTED, Uri.parse("file:///storage/OTHER-0000")).putExtra(StorageVolume.EXTRA_STORAGE_VOLUME, inside)
        assertEquals("primary", SafTree.volumeOf(mount))
    }

    @Test
    fun theVolumeOfABroadcastComesFromItsPath() {
        assertEquals(VOLUME.lowercase(), SafTree.volumeOf(Intent(Intent.ACTION_MEDIA_EJECT, Uri.parse("file:///storage/$VOLUME"))))
        val primary = Uri.fromFile(Environment.getExternalStorageDirectory())
        assertEquals("primary", SafTree.volumeOf(Intent(Intent.ACTION_MEDIA_MOUNTED, primary)))
        assertEquals(VOLUME.lowercase(), SafTree.volumeOf(tree))
        assertEquals("primary", SafTree.volumeOf(INTERNAL))
        assertNull(SafTree.volumeOf(DocumentsContract.buildTreeDocumentUri("net.seilent.funeplayer.none", "t")))
    }

    companion object {
        const val EXTERNAL = "com.android.externalstorage.documents"
        const val VOLUME = "ABCD-1234"
        const val BOUND = 200L
        const val CAP = 300L
        const val FILE = "$VOLUME:Music/a/1.flac"
        val INTERNAL: Uri = DocumentsContract.buildTreeDocumentUri(EXTERNAL, "primary:Music")
        val BYTES = "fLaC tree bytes".toByteArray()
    }
}
