package net.seilent.funeplayer.settings

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class EqProvider : ContentProvider() {
    var answer: (Array<out String>?) -> Cursor? = { null }
    val calls = mutableListOf<String>()

    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = answer(projection)

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        calls += method
        return null
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EqFileTest {
    private val ctx get() = RuntimeEnvironment.getApplication()

    private val logs = mutableListOf<String>()

    private fun file(name: String, text: ByteArray): Uri = Uri.fromFile(File(ctx.cacheDir, name).also { it.writeBytes(text) })

    private fun text(uri: Uri): String? = eqFile(ctx, uri, { logs += it }).second

    @Test
    fun aFileOverTheCapOrUnreadableReadsNull() {
        assertEquals(EQ_KIB shl EQ_SHIFT, eqCap())
        assertNull(text(file("over.txt", ByteArray(eqCap() + 1) { 'a'.code.toByte() })))
        assertEquals(emptyList<String>(), logs)
        assertEquals("a".repeat(eqCap()), text(file("full.txt", ByteArray(eqCap()) { 'a'.code.toByte() })))
        assertEquals("gone.txt" to null, eqFile(ctx, Uri.fromFile(File(ctx.cacheDir, "gone.txt")), { logs += it }))
        assertTrue(logs.toString(), logs.single().startsWith("eq import: java.io.FileNotFoundException"))
        assertEquals(AUTOEQ, text(file("room.txt", AUTOEQ.toByteArray())))
    }

    @Test
    fun aNameWithNoDisplayNameIsTheLastSegmentAfterItsLastSlash() {
        assertEquals("Room One.txt", eqName(ctx, file("Room One.txt", AUTOEQ.toByteArray())))
        assertEquals("Room.txt", eqName(ctx, Uri.parse("file:///eq/primary%3AEQ%2FRoom.txt")))
    }

    @Test
    fun aProviderThatThrowsAnswersImportFailedAndAnythingElseFailsPlainly() {
        val p = Robolectric.buildContentProvider(EqProvider::class.java).create(AUTHORITY).get()
        val uri = Uri.parse("content://$AUTHORITY/document/primary%3AEQ%2FRoom.txt")
        p.answer = { throw SecurityException("revoked") }
        assertEquals("Room.txt" to null, eqFile(ctx, uri, { logs += it }))
        assertEquals(listOf("eq import: java.lang.SecurityException: revoked"), logs)
        p.answer = { MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(ROOM)) } }
        val broken = object : InputStream() {
            override fun read(): Int = throw IllegalStateException("provider io")
        }
        shadowOf(ctx.contentResolver).registerInputStreamSupplier(uri) { broken }
        assertEquals(ROOM to null, eqFile(ctx, uri, { logs += it }))
        assertEquals("eq import: java.lang.IllegalStateException: provider io", logs.last())
        p.answer = { throw ArithmeticException("bug") }
        assertThrows(ArithmeticException::class.java) { eqFile(ctx, uri, { logs += it }) }
        assertEquals(2, logs.size)
    }

    private fun document(size: Long?): Pair<EqProvider, Uri> {
        val p = Robolectric.buildContentProvider(EqProvider::class.java).create(AUTHORITY).get()
        p.answer = { cols ->
            if (cols?.single() == OpenableColumns.SIZE) {
                MatrixCursor(arrayOf(OpenableColumns.SIZE)).apply { addRow(arrayOf(size)) }
            } else {
                MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(EXPORTED)) }
            }
        }
        return p to Uri.parse("content://$AUTHORITY/document/primary%3ADownload%2F$EXPORTED")
    }

    @Test
    fun writeEqWritesTheTextAndReadsItsName() {
        val (_, uri) = document(0)
        val out = ByteArrayOutputStream()
        shadowOf(ctx.contentResolver).registerOutputStream(uri, out)
        assertEquals(EXPORTED, writeEq(ctx, uri, AUTOEQ, { logs += it }))
        assertEquals(AUTOEQ, out.toString(Charsets.UTF_8.name()))
        assertEquals(emptyList<String>(), logs)
    }

    @Test
    fun aProviderAnswerOnOpenOrWriteReadsNull() {
        val (p, uri) = document(0)
        shadowOf(ctx.contentResolver).registerOutputStreamSupplier(uri) { throw FileNotFoundException("gone") }
        assertNull(writeEq(ctx, uri, AUTOEQ, { logs += it }))
        assertEquals("eq export: java.io.FileNotFoundException: gone", logs.first())
        val full = object : OutputStream() {
            override fun write(b: Int) = throw IOException("no space")
        }
        shadowOf(ctx.contentResolver).registerOutputStream(uri, full)
        assertNull(writeEq(ctx, uri, AUTOEQ, { logs += it }))
        assertTrue(logs.toString(), "eq export: java.io.IOException: no space" in logs)
        assertEquals("the empty document the picker made is removed each time", listOf(DELETE, DELETE), p.calls)
        val (q, kept) = document(SIZE)
        shadowOf(ctx.contentResolver).registerOutputStream(kept, full)
        assertNull(writeEq(ctx, kept, AUTOEQ, { logs += it }))
        assertEquals("a document that held bytes is kept", emptyList<String>(), q.calls)
    }

    private companion object {
        const val EQ_KIB = 64
        const val EQ_SHIFT = 10
        const val AUTOEQ = "Preamp: -3 dB\n"
        const val AUTHORITY = "net.seilent.funeplayer.eqtest"
        const val ROOM = "Room One.txt"
        const val EXPORTED = "Room One ParametricEQ.txt"
        const val DELETE = "android:deleteDocument"
        const val SIZE = 12L
    }
}
