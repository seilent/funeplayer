package net.seilent.funeplayer.engine

import android.provider.DocumentsContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RootAddTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val app = RuntimeEnvironment.getApplication()
    private val tree = DocumentsContract.buildTreeDocumentUri(EXTERNAL, "primary:Music")

    private fun saf(dir: File) = SafTree(app, dir, SafTree.BOUND_MS) { emptyList() }

    private fun answer(bytes: ByteArray): Pair<Int, String> = JniCodec.In(bytes).let { it.int() to it.text() }

    @Test
    fun aRootsWriteThatFailsIsUnwrittenWithItsLineAndTheRestAddOrThrow() {
        val (unwritten, line) = answer(rootAdd(saf(tmp.newFile()), tree.toString()))
        assertEquals(ROOT_UNWRITTEN, unwritten)
        assertTrue(line, line.startsWith("roots not written: ") && line.length > "roots not written: ".length)
        val saf = saf(tmp.newFolder())
        assertEquals(ROOT_ADDED to "", answer(rootAdd(saf, tree.toString())))
        assertEquals(listOf(tree), saf.list().map { it.uri })
        assertThrows(IllegalArgumentException::class.java) { rootAdd(saf, "content://$EXTERNAL/document/primary%3AMusic") }
    }

    companion object {
        const val EXTERNAL = "com.android.externalstorage.documents"
    }
}
