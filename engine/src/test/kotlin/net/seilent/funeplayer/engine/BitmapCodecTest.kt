package net.seilent.funeplayer.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BitmapCodecTest {
    private fun jpeg(w: Int, h: Int): ByteArray = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(w, h, BufferedImage.TYPE_INT_RGB), "jpg", it) }.toByteArray()

    @Test
    fun aLargePickDecodesWithinTheSideSquared() {
        val p = BitmapCodec().decode(jpeg(8000, 6000), 4096)!!
        try {
            assertTrue("${p.w}x${p.h}", p.w.toLong() * p.h <= 4096L * 4096)
            assertEquals(4000 to 3000, p.w to p.h)
        } finally {
            p.release()
        }
    }
}
