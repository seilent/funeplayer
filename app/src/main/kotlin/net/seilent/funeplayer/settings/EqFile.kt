package net.seilent.funeplayer.settings

import android.content.Context
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.BadParcelableException
import android.os.NetworkOnMainThreadException
import android.os.OperationCanceledException
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import net.seilent.funekit.gen.Tok
import java.io.IOException

private const val KIB = 10
private const val IMPORT = "eq import:"
private const val EXPORT = "eq export:"

val eqTypes = arrayOf("text/plain", "application/octet-stream", "*/*")

fun eqCap(): Int = Tok.eq_fileMaxKib.toInt() shl KIB

fun readEq(context: Context, uri: Uri): String? =
    context.contentResolver.openInputStream(uri)?.use { s ->
        val cap = eqCap()
        val b = ByteArray(cap + 1)
        var n = 0
        while (n < b.size) {
            val got = s.read(b, n, b.size - n)
            if (got < 0) break
            n += got
        }
        if (n > cap) null else String(b, 0, n, Charsets.UTF_8)
    }

fun eqLeaf(uri: Uri): String = uri.lastPathSegment.orEmpty().substringAfterLast('/')

fun eqName(context: Context, uri: Uri): String =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> c.takeIf { it.moveToFirst() }?.getString(0) }
        ?: eqLeaf(uri)

fun eqFile(context: Context, uri: Uri, log: (String) -> Unit): Pair<String, String?> {
    val name = provided(IMPORT, log) { eqName(context, uri) } ?: return eqLeaf(uri) to null
    return name to provided(IMPORT, log) { readEq(context, uri) }
}

fun writeEq(context: Context, uri: Uri, text: String, log: (String) -> Unit): String? {
    val r = context.contentResolver
    val size = provided(EXPORT, log) { r.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c -> c.takeIf { it.moveToFirst() && !it.isNull(0) }?.getLong(0) } }
    val wrote = provided(EXPORT, log) {
        (r.openOutputStream(uri, "wt") ?: throw IOException("no stream")).use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }
    if (wrote == null) {
        if (size == 0L) provided(EXPORT, log) { DocumentsContract.deleteDocument(r, uri) }
        return null
    }
    return provided(EXPORT, log) { eqName(context, uri) } ?: eqLeaf(uri)
}

private fun <T> provided(prefix: String, log: (String) -> Unit, read: () -> T): T? = try {
    read()
} catch (e: Exception) {
    if (!answered(e)) throw e
    log("$prefix $e")
    null
}

private fun answered(e: Exception): Boolean =
    e is IOException || e is SecurityException || e is IllegalArgumentException || e is IllegalStateException ||
        e is NullPointerException || e is UnsupportedOperationException || e is SQLiteException ||
        e is OperationCanceledException || e is BadParcelableException || e is NetworkOnMainThreadException
