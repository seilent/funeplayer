package net.seilent.funeplayer.client

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.wire.Answer
import net.seilent.funeplayer.wire.Call
import net.seilent.funeplayer.wire.Item
import net.seilent.funeplayer.wire.Query
import net.seilent.funeplayer.wire.Reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FakePhotoTest {
    @Test
    fun aMadeUpLibraryAnswersNoPhotoAndNoCreditsAndKeepsItsSwitch() = runTest {
        val side = startPlayer(FakeSet.Main, 1)
        val g = side.fake.library.generation.value
        assertEquals(Answer.Photo(null), side.native.query(g, Query.Photo(1)))
        assertEquals(Answer.Photo(null), side.native.query(g, Query.PhotoOf("Mika")))
        assertEquals(Answer.Credits(0, 0, emptyList()), side.native.query(g, Query.Credits(0, 500)))
        assertNull(side.native.photo(g, "card r0 artist 0000000000000001 64 1700000000 65535 65535", 0, 8, 8, null))
        assertTrue(side.native.items().contains(Item.PhotoState(true, 0)))
        assertEquals(Reply.Done, side.engine.call(Call.ArtistPhoto(false)))
        assertTrue(side.native.items().contains(Item.PhotoState(false, 1)))
    }
}
