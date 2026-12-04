package net.seilent.funeplayer.probe

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.provider.BaseColumns
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import net.seilent.funeplayer.settings.volumeRoot
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream

class ProbeActivity : Activity() {
    private class Vol(val uuid: String?, val primary: Boolean, val desc: String?, val removable: Boolean, val state: String?, val root: File?, val media: String) {
        fun names() = listOfNotNull(uuid, media, desc, if (primary) "primary" else null)

        fun json(): JSONObject = JSONObject().put("uuid", uuid ?: JSONObject.NULL).put("primary", primary).put("description", desc ?: JSONObject.NULL)
            .put("removable", removable).put("state", state ?: JSONObject.NULL).put("root", root?.path ?: JSONObject.NULL).put("media", media)
    }

    private class Row(val id: Long, val type: Int)

    private val out = JSONObject()
    private val files = JSONObject()
    private val names = sortedSetOf<String>().apply { EXTS.forEach { add("probe.$it") } }
    private val safOut = JSONObject()
    private lateinit var dir: String
    private lateinit var folder: File

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dir = intent.getStringExtra("dir")?.trim('/')?.takeIf { it.isNotEmpty() } ?: DIR
        val v = header() ?: return emit()
        folder = File(v.root, dir)
        if (!intent.getBooleanExtra("saf", false)) {
            direct(v)
            return emit()
        }
        val id = "${if (v.primary) "primary" else v.uuid}:$dir"
        out.put("saf", safOut.put("expected", id))
        val held = try {
            val grants = contentResolver.persistedUriPermissions
            safOut.put("grants", JSONArray(grants.map { it.uri.toString() }))
            grants.firstOrNull { it.isReadPermission && it.uri.authority == AUTH && runCatching { DocumentsContract.getTreeDocumentId(it.uri) }.getOrNull() == id }?.uri
        } catch (t: Throwable) {
            safOut.put("grantsError", fail(JSONObject(), t))
            null
        }
        if (held != null) {
            saf(held, true)
            return emit()
        }
        if (savedInstanceState != null) return
        try {
            val initial = DocumentsContract.buildDocumentUri(AUTH, id)
            safOut.put("initial", initial.toString())
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),
                PICK,
            )
        } catch (t: Throwable) {
            fail(safOut, t)
            emit()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK) return
        val tree = data?.data
        if (resultCode != RESULT_OK || tree == null) {
            safOut.put("error", "picker rc $resultCode")
            return emit()
        }
        try {
            contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            safOut.put("persisted", true)
        } catch (t: Throwable) {
            safOut.put("persisted", false).put("persist", fail(JSONObject(), t))
        }
        saf(tree, false)
        emit()
    }

    private fun header(): Vol? {
        out.put("sdk", Build.VERSION.SDK_INT).put("release", Build.VERSION.RELEASE).put("model", Build.MODEL).put("display", Build.DISPLAY)
        out.put("perm", JSONObject().put("READ_MEDIA_AUDIO", granted(Manifest.permission.READ_MEDIA_AUDIO)).put("READ_EXTERNAL_STORAGE", granted(Manifest.permission.READ_EXTERNAL_STORAGE)))
        if (Build.VERSION.SDK_INT >= 29) out.put("legacy", Environment.isExternalStorageLegacy())
        val want = intent.getStringExtra("volume")
        out.put("dir", dir).put("volume", want ?: JSONObject.NULL)
        val vols = try {
            volumes()
        } catch (t: Throwable) {
            out.put("volumesError", fail(JSONObject(), t))
            return null
        }
        out.put("volumes", JSONArray(vols.map { it.json() }))
        val v = vols.firstOrNull { if (want == null) it.primary else it.names().any { n -> n.equals(want, true) } }
        if (v == null || v.root == null) {
            out.put("error", if (v == null) "volume not found" else "volume has no path")
            return null
        }
        out.put("folder", File(v.root, dir).path)
        return v
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun volumes(): List<Vol> {
        val sm = getSystemService(StorageManager::class.java)
        return sm.storageVolumes.map { v ->
            val root = volumeRoot(sm, v)
            val media = if (Build.VERSION.SDK_INT >= 30) {
                v.mediaStoreVolumeName.orEmpty()
            } else if (Build.VERSION.SDK_INT >= 29) {
                if (v.isPrimary) MediaStore.VOLUME_EXTERNAL_PRIMARY else v.uuid?.lowercase().orEmpty()
            } else {
                "external"
            }
            Vol(v.uuid, v.isPrimary, v.getDescription(this), v.isRemovable, v.state, root, media)
        }
    }

    private fun direct(v: Vol) {
        val d = JSONObject().put("exists", folder.exists()).put("directory", folder.isDirectory).put("canRead", folder.canRead())
        out.put("file", d)
        val listed = try {
            folder.list()?.toSet()
        } catch (t: Throwable) {
            fail(d, t)
            null
        }
        d.put("listed", listed?.size ?: JSONObject.NULL)
        listed?.let { names.addAll(it) }
        val rows = mediaRows(v)
        names.addAll(rows.keys)
        for (name in names) {
            val f = File(folder, name)
            val a = entry(name, "file").put("seen", listed?.contains(name) == true)
            try {
                FileInputStream(f).use { s ->
                    val b = ByteArray(16)
                    val n = s.read(b)
                    a.put("read", true).put("head", hex(b, n))
                }
                a.put("regular", f.isFile)
            } catch (t: Throwable) {
                fail(a, t)
            }
            val p = entry(name, "posix")
            try {
                Os.stat(f.path)
                p.put("seen", true)
            } catch (t: Throwable) {
                p.put("stat", fail(JSONObject(), t))
            }
            try {
                val fd = Os.open(f.path, OsConstants.O_RDONLY, 0)
                try {
                    head(p, fd)
                } finally {
                    Os.close(fd)
                }
            } catch (t: Throwable) {
                fail(p, t)
            }
            val m = entry(name, "mediastore")
            val r = rows[name] ?: continue
            m.put("seen", true).put("mediaType", r.type)
            read(m) { contentResolver.openFileDescriptor(ContentUris.withAppendedId(MediaStore.Files.getContentUri(v.media), r.id), "r") }
            if (r.type == MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO) {
                val au = JSONObject().put("read", false).put("regular", JSONObject.NULL)
                m.put("audio", au)
                read(au) { contentResolver.openFileDescriptor(ContentUris.withAppendedId(MediaStore.Audio.Media.getContentUri(v.media), r.id), "r") }
            }
        }
        playlists(v)
    }

    private fun mediaRows(v: Vol): Map<String, Row> {
        val m = JSONObject()
        out.put("mediastore", m)
        val rows = HashMap<String, Row>()
        try {
            val uri = MediaStore.Files.getContentUri(v.media)
            val q = Build.VERSION.SDK_INT >= 29
            val sel = if (q) "${MediaStore.MediaColumns.RELATIVE_PATH} = ?" else "${MediaStore.MediaColumns.DATA} LIKE ?"
            val arg = if (q) "$dir/" else "${folder.path}/%"
            m.put("uri", uri.toString()).put("selection", sel).put("arg", arg)
            val cols = arrayOf(BaseColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.SIZE, MediaStore.Files.FileColumns.MEDIA_TYPE, MediaStore.MediaColumns.DATA)
            val list = JSONArray()
            m.put("rows", list)
            checkNotNull(contentResolver.query(uri, if (q) cols + MediaStore.MediaColumns.RELATIVE_PATH else cols, sel, arrayOf(arg), null)) { "null cursor" }.use { c ->
                while (c.moveToNext()) {
                    val data = if (c.isNull(5)) null else c.getString(5)
                    val name = (if (c.isNull(1)) null else c.getString(1)) ?: data?.let { File(it).name }
                    list.put(JSONObject().put("id", c.getLong(0)).put("name", name ?: JSONObject.NULL).put("mime", c.str(2)).put("size", c.num(3)).put("mediaType", c.getInt(4))
                        .put("data", data ?: JSONObject.NULL).put("relativePath", if (q) c.str(6) else JSONObject.NULL))
                    if (name != null && (q || data?.let { File(it).parent } == folder.path)) rows[name] = Row(c.getLong(0), c.getInt(4))
                }
            }
        } catch (t: Throwable) {
            fail(m, t)
        }
        return rows
    }

    private fun playlists(v: Vol) {
        val p = JSONObject()
        out.put("playlists", p)
        try {
            val uri = MediaStore.Audio.Playlists.getContentUri(v.media)
            p.put("uri", uri.toString())
            val list = JSONArray()
            p.put("rows", list)
            var total = 0
            checkNotNull(contentResolver.query(uri, arrayOf(BaseColumns._ID, MediaStore.Audio.PlaylistsColumns.NAME, MediaStore.MediaColumns.DATA), null, null, null)) { "null cursor" }.use { c ->
                while (c.moveToNext()) {
                    total++
                    val data = if (c.isNull(2)) null else c.getString(2)
                    if (data != null && File(data).parent == folder.path) list.put(JSONObject().put("id", c.getLong(0)).put("name", c.str(1)).put("data", data))
                }
            }
            p.put("total", total)
        } catch (t: Throwable) {
            fail(p, t)
        }
    }

    private fun saf(tree: Uri, reused: Boolean) {
        out.put("saf", safOut.put("tree", tree.toString()).put("reused", reused))
        val docs = HashMap<String, String>()
        val meta = HashMap<String, JSONObject>()
        try {
            val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
            checkNotNull(contentResolver.query(kids, cols, null, null, null)) { "null cursor" }.use { c ->
                while (c.moveToNext()) {
                    val name = if (c.isNull(1)) null else c.getString(1)
                    if (name != null) {
                        docs[name] = c.getString(0)
                        meta[name] = JSONObject().put("mime", c.str(2)).put("size", c.num(3)).put("modified", c.num(4))
                    }
                }
            }
            safOut.put("listed", docs.size)
        } catch (t: Throwable) {
            fail(safOut, t)
        }
        names.addAll(docs.keys)
        for (name in names) {
            val o = entry(name, "saf")
            val id = docs[name] ?: continue
            o.put("seen", true).put("meta", meta[name])
            read(o) { contentResolver.openFileDescriptor(DocumentsContract.buildDocumentUriUsingTree(tree, id), "r") }
        }
    }

    private fun entry(name: String, path: String): JSONObject {
        val f = files.optJSONObject(name) ?: JSONObject().also { files.put(name, it) }
        return JSONObject().put("seen", false).put("read", false).put("regular", JSONObject.NULL).also { f.put(path, it) }
    }

    private fun read(o: JSONObject, open: () -> ParcelFileDescriptor?) {
        try {
            checkNotNull(open()) { "null descriptor" }.use { head(o, it.fileDescriptor) }
        } catch (t: Throwable) {
            fail(o, t)
        }
    }

    private fun head(o: JSONObject, fd: FileDescriptor) {
        val b = ByteArray(16)
        val n = Os.read(fd, b, 0, b.size)
        o.put("read", true).put("head", hex(b, n))
        o.put("regular", OsConstants.S_ISREG(Os.fstat(fd).st_mode))
    }

    private fun hex(b: ByteArray, n: Int) = b.take(maxOf(n, 0)).joinToString("") { "%02x".format(it) }

    private fun fail(o: JSONObject, t: Throwable): JSONObject {
        o.put("error", t.javaClass.name).put("message", t.message ?: JSONObject.NULL)
        if (t is ErrnoException) o.put("errno", OsConstants.errnoName(t.errno) ?: JSONObject.NULL)
        return o
    }

    private fun Cursor.str(i: Int): Any = if (isNull(i)) JSONObject.NULL else getString(i)

    private fun Cursor.num(i: Int): Any = if (isNull(i)) JSONObject.NULL else getLong(i)

    private fun emit() {
        val now = System.currentTimeMillis() / 1000
        val f = getExternalFilesDir(null)?.let { File(it, "probe-$now.json") }
        out.put("time", now).put("out", f?.path ?: JSONObject.NULL).put("files", files)
        var s = out.toString()
        try {
            checkNotNull(f) { "no external files dir" }.writeText(s)
        } catch (t: Throwable) {
            out.put("outError", fail(JSONObject(), t))
            s = out.toString()
        }
        if (s.length <= LINE) {
            Log.i(TAG, s)
        } else {
            val parts = s.chunked(LINE)
            parts.forEachIndexed { i, x -> Log.i(TAG, "${i + 1}/${parts.size} $x") }
        }
        finish()
    }

    companion object {
        const val TAG = "fpprobe"
        const val DIR = "Music/funeplayer-probe"
        const val AUTH = "com.android.externalstorage.documents"
        const val PICK = 1
        const val LINE = 3000
        val EXTS = listOf("flac", "lrc", "cue", "m3u8", "m3u")
    }
}
