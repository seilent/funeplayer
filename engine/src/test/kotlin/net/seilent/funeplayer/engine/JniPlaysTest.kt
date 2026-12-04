package net.seilent.funeplayer.engine

import net.seilent.funekit.artist.Listen
import net.seilent.funekit.core.PlayEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class JniPlaysTest {
    private fun bytes(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(HEX).toByte() }

    @Test
    fun playsMatchTheNativeGoldenBytes() {
        val p = JniCodec.playsOf(bytes(GOLDEN))
        assertEquals(0x0102030405060708L, p.log)
        assertTrue(p.more)
        assertEquals(listOf(PlayEntry(3, 1_700_000_011, 200_000, "a", "b", listOf("b"), emptyList(), null, null, 2, 0, liveSeen = false)), p.entries)
    }

    @Test
    fun aNativePlayStartsInUtcWhateverTheZone() {
        val e = JniCodec.playsOf(bytes(GOLDEN)).entries.single()
        assertEquals(1_700_000_011L, Listen.of(e, ZoneId.of("Asia/Tokyo"))?.startS)
    }

    private companion object {
        const val HEX = 16
        const val GOLDEN = "080706050403020101000000010000000300000000000000010000000bf15365000000000100000000000000400d0300000000000200000001000000610100000062000000000000000001000000010000006200000000"
    }
}
