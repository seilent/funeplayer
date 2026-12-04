package net.seilent.funeplayer.client

import kotlinx.coroutines.flow.StateFlow
import net.seilent.funeplayer.wire.Answer
import net.seilent.funeplayer.wire.ArtRow
import net.seilent.funeplayer.wire.ArtView
import net.seilent.funeplayer.wire.Item
import net.seilent.funeplayer.wire.PhotoCredit
import net.seilent.funeplayer.wire.PhotoRef
import net.seilent.funeplayer.wire.PickWindow
import net.seilent.funeplayer.wire.Reply

interface Photos {
    sealed interface Ask {
        data class Track(val id: Long) : Ask

        data class Artist(val name: String) : Ask
    }

    val on: StateFlow<Boolean>
    val revision: StateFlow<Long>
    val art: StateFlow<ArtView>
    val browsing: StateFlow<Item.BrowseState>

    suspend fun ref(ask: Ask): PhotoRef?

    suspend fun bytes(ref: PhotoRef, w: Int, h: Int): ByteArray?

    suspend fun credits(): List<PhotoCredit>

    suspend fun setOn(on: Boolean)

    suspend fun block(ref: PhotoRef, wrong: Boolean): String?

    suspend fun unblock(row: ArtRow)

    suspend fun lists(): Answer.ArtLists

    suspend fun setSources(order: List<String>, on: List<String>)

    suspend fun setKey(key: String)

    suspend fun clear(source: String?): Int

    suspend fun usage(): Answer.ArtUsage

    suspend fun pickFor(ask: Ask): Answer.PickFor

    suspend fun browse(name: String, mbid: String?, px: Int, query: String): Long

    suspend fun tiles(session: Long, from: Int): Answer.Browse

    suspend fun tile(session: Long, n: Int): ByteArray?

    suspend fun offer(session: Long, tile: Int, name: String): Reply.Offers

    suspend fun gallery(file: String, name: String): Reply.Offers

    suspend fun link(text: String, name: String): Reply.Offers

    suspend fun preview(offer: Long, n: Int): ByteArray?

    suspend fun stop(id: Long)

    suspend fun pick(offer: Long, n: Int, window: PickWindow?, name: String, mbid: String?, library: Boolean)

    suspend fun undoPick(row: ArtRow)

    suspend fun tryAgain(row: ArtRow)
}
