package net.seilent.funeplayer.launcher.ui

import net.seilent.funekit.api.engine.Root
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CardReturnedTest {
    private fun root(id: Long, available: Boolean) = Root(id, "content://a/tree/primary%3A$id", available)

    @Test
    fun aRootComingBackIsACardChange() {
        assertTrue(cardReturned(listOf(root(0, false), root(1, true)), listOf(root(0, true), root(1, true))))
    }

    @Test
    fun anEjectIsNoCardChange() {
        assertFalse(cardReturned(listOf(root(0, true)), listOf(root(0, false))))
    }

    @Test
    fun aNewRootIsNoCardChange() {
        assertFalse(cardReturned(emptyList(), listOf(root(0, true))))
        assertFalse(cardReturned(listOf(root(0, true)), listOf(root(0, true), root(1, true))))
        assertFalse(cardReturned(listOf(root(0, false)), listOf(root(0, false), root(1, true))))
    }
}
