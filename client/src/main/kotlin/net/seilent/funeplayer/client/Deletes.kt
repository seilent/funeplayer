package net.seilent.funeplayer.client

import net.seilent.funekit.api.Kind
import net.seilent.funeplayer.wire.DeleteOffer
import net.seilent.funeplayer.wire.Reply

interface Deletes {
    suspend fun offer(album: Long, generation: Long): DeleteOffer?

    suspend fun chapterOffer(track: Long, generation: Long): DeleteOffer?

    suspend fun deleting(kind: Kind, id: Long, generation: Long): Boolean

    suspend fun delete(kind: Kind, id: Long, generation: Long, songs: Int): Reply.Deleted
}
