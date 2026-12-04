package net.seilent.funeplayer.client

import android.os.Bundle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import net.seilent.funekit.api.ArtRef
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.Page
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.api.Row
import net.seilent.funeplayer.engine.ArtFile
import net.seilent.funeplayer.engine.FuneEngine
import net.seilent.funeplayer.engine.Native
import net.seilent.funeplayer.engine.NativeEvent
import net.seilent.funeplayer.wire.Answer
import net.seilent.funeplayer.wire.Call
import net.seilent.funeplayer.wire.Item
import net.seilent.funeplayer.wire.Query
import net.seilent.funeplayer.wire.Wire
import net.seilent.funeplayer.wire.readAnswer
import net.seilent.funeplayer.wire.writeQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PageBudgetTest {
    private class Wide : Native {
        val asked = CopyOnWriteArrayList<Query>()

        fun row(i: Int) = Row(i.toLong(), Kind.Song, "$i " + "x".repeat(TITLE), "", null)

        override fun listen(sink: (NativeEvent) -> Unit) = Unit

        override fun post(id: Long, call: Call) = Unit

        override fun duck(on: Boolean) = Unit

        override fun state() = PlayerState()

        override fun items(): List<Item> = listOf(Item.Generation(1, true))

        override fun query(generation: Long, query: Query): Answer {
            asked += query
            return when (query) {
                is Query.Rows -> Answer.Paged(page(query.offset, query.count))
                is Query.Jump -> Answer.Paged(page(JUMP_AT, query.count))
                else -> throw IllegalArgumentException(query.toString())
            }
        }

        override fun art(generation: Long, ref: ArtRef, maxSide: Int): ArtFile? = null

        private fun page(offset: Int, count: Int): Page {
            val from = offset.coerceIn(0, TOTAL)
            val to = minOf(from + count, TOTAL)
            return Page(1, from, TOTAL, (from until to).map { row(it) })
        }
    }

    private fun TestScope.rig(native: Wide): Rig {
        val run = StandardTestDispatcher(testScheduler)
        val engine = FuneEngine(native, backgroundScope, clock(), run, run, LEASE, 1)
        return connect(engine, Remote(engine.binder))
    }

    @Test
    fun anAnswerOverTheBudgetStopsAtTheBudgetAndTheClientReadsThePageWhole() = runTest {
        val native = Wide()
        val rig = rig(native)
        val g = rig.client.library.generation.value
        val args = Bundle().apply { putByteArray(Wire.QUERY, Wire.bytes { writeQuery(Query.Rows(Listing.Songs, 0, ROWS)) }) }
        val blob = rig.provider.query(Wire.pages(AUTHORITY, g), null, args, null).use {
            assertTrue(it.moveToFirst())
            it.getBlob(0)
        }
        assertTrue(blob.size.toString(), blob.size <= BUDGET)
        val short = checkNotNull((Wire.read(blob) { readAnswer() } as Answer.Paged).page)
        assertTrue(short.rows.size.toString(), short.rows.isNotEmpty() && short.rows.size < ROWS)
        assertEquals((0 until short.rows.size).map { native.row(it) }, short.rows)

        native.asked.clear()
        val page = rig.client.library.view().page(Listing.Songs, 0, ROWS)
        assertEquals(g, page.generation)
        assertEquals((0 until ROWS).map { native.row(it) }, page.rows)
        assertTrue(native.asked.size.toString(), native.asked.size > 1)
        assertTrue(native.asked.all { it is Query.Rows })
    }

    @Test
    fun aShortJumpPageIsFinishedThroughRowsFromItsOffset() = runTest {
        val native = Wide()
        val rig = rig(native)
        val page = checkNotNull(rig.client.library.view().jump(Listing.Songs, LETTER, ROWS))
        assertEquals(JUMP_AT, page.offset)
        assertEquals((JUMP_AT until JUMP_AT + ROWS).map { native.row(it) }, page.rows)
        assertTrue(native.asked.first() is Query.Jump)
        val rest = native.asked.drop(1)
        assertTrue(rest.toString(), rest.isNotEmpty() && rest.all { it is Query.Rows && it.offset > JUMP_AT })
    }

    private companion object {
        const val TITLE = 4_000
        const val TOTAL = 2_000
        const val ROWS = 500
        const val JUMP_AT = 600
        const val LETTER = 3
        const val BUDGET = 1_048_576
    }
}
