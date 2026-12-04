package net.seilent.funeplayer.launcher.ui

import kotlinx.coroutines.runBlocking
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.Repeat
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funekit.screens.host.queueRows
import net.seilent.funekit.screens.music.MusicSource
import org.junit.Assert.assertEquals
import org.junit.Test

private const val NEXT = 4

class QueueRowsTest {
    private val fake = frozenFake(FakeSet.Demo)
    private val src = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)

    private fun songs(n: Int): List<Long> = runBlocking { fake.library.view().page(Listing.Songs, 0, n).rows.map { it.id } }

    private fun shown(ids: List<Long>, index: Int, repeat: Repeat): Pair<Long?, List<Long>> = runBlocking {
        fake.player.play(ids, index, 0)
        fake.player.repeat(repeat)
        val s = fake.player.state.value
        assertEquals(index, s.index)
        assertEquals(repeat, s.repeat)
        val (prev, rows) = queueRows(src, s, NEXT)
        prev to rows.map { it.id }
    }

    @Test
    fun repeatAllWrapsToAtMostTheOtherTracksAndNeverTheCurrentOne() {
        val ids = songs(3)
        assertEquals(ids[0] to listOf(ids[1], ids[2], ids[0]), shown(ids, 1, Repeat.All))
        assertEquals(ids[1] to listOf(ids[2], ids[0], ids[1]), shown(ids, 2, Repeat.All))
        val one = songs(1)
        assertEquals(null to one, shown(one, 0, Repeat.All))
        val long = songs(NEXT + 3)
        assertEquals(long[0] to long.subList(1, NEXT + 2), shown(long, 1, Repeat.All))
    }

    @Test
    fun withoutRepeatAllTheNextLinesStopAtTheQueueEnd() {
        val ids = songs(3)
        assertEquals(ids[1] to listOf(ids[2]), shown(ids, 2, Repeat.Off))
    }
}
