package net.seilent.funeplayer.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.api.Disconnected
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class WhenOfferedTest {
    private val logs = mutableListOf<String>()

    private fun offered(thrown: Exception) = runBlocking { whenOffered({ logs += it }, "output") { throw thrown } }

    @Test
    fun whenOfferedLogsANotOfferedRefusalAndThePlayersGoing() {
        offered(IllegalArgumentException("output not offered"))
        offered(Disconnected())
        assertEquals(listOf("output: output not offered", "output: player disconnected"), logs)
    }

    @Test
    fun whenOfferedThrowsAnythingElse() {
        val broken = IllegalStateException("broken")
        assertSame(broken, assertThrows(IllegalStateException::class.java) { offered(broken) })
        val cancel = CancellationException("cancelled")
        assertSame(cancel, assertThrows(CancellationException::class.java) { offered(cancel) })
        assertEquals(emptyList<String>(), logs)
    }
}
