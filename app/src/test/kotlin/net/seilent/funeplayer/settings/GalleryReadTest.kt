package net.seilent.funeplayer.settings

import android.graphics.Bitmap
import android.net.Uri
import net.seilent.funeplayer.wire.Wire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class GalleryReadTest {
    private val ctx get() = RuntimeEnvironment.getApplication()

    private val logs = mutableListOf<String>()

    private fun file(name: String, bytes: ByteArray): Uri = Uri.fromFile(File(ctx.filesDir, name).also { it.writeBytes(bytes) })

    @Test
    fun aFileThatIsNoImageStagesAsNotAnImageAndAnUnreadFileAsNothing() {
        assertEquals("a file that is no image stages as not an image", GalleryRead.Staged.NotImage, GalleryRead.stage(ctx, file("a.txt", TEXT.toByteArray()), { logs += it }))
        assertNull(GalleryRead.stage(ctx, Uri.fromFile(File(ctx.filesDir, "gone.jpg")), { logs += it }))
        assertTrue(logs.toString(), logs.single().startsWith("gallery read: java.io.FileNotFoundException"))
        val png = ByteArrayOutputStream().also { Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 0, it) }.toByteArray()
        val ok = GalleryRead.stage(ctx, file("a.png", png), { logs += it }) as GalleryRead.Staged.Ok
        assertTrue(File(File(ctx.cacheDir, Wire.PICKIN), ok.name).isFile)
    }

    private companion object {
        const val TEXT = "not a photo"
        const val W = 6
        const val H = 8
    }
}
