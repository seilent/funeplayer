package net.seilent.funeplayer.launcher.ui

import android.graphics.BitmapFactory
import android.os.Build
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.flowWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.kit.art.configFor
import net.seilent.funekit.screens.host.PhoneSession
import net.seilent.funekit.screens.music.nowplaying.NpFeed
import net.seilent.funekit.screens.music.nowplaying.NpPicture
import net.seilent.funekit.screens.music.nowplaying.PhoneTrack
import net.seilent.funekit.screens.music.nowplaying.Variant
import net.seilent.funeplayer.client.Photos
import net.seilent.funeplayer.wire.PhotoRef
import kotlin.coroutines.CoroutineContext

data class BackdropInputs(val photos: Photos?, val player: StateFlow<PlayerState>?, val w: Int, val h: Int, val safe: Boolean)

private data class Want(val photos: Photos, val ask: Photos.Ask, val title: String, val w: Int, val h: Int, val revision: Long)

private class Drawn(val ref: PhotoRef, val w: Int, val h: Int, val picture: NpPicture)

class ArtistPhoto(val picture: StateFlow<NpPicture?>, private val shown: () -> PhotoRef?, private val asked: () -> Photos.Ask? = { null }) {
    fun ref(): PhotoRef? = shown()

    fun ask(): Photos.Ask? = asked()
}

@OptIn(ExperimentalCoroutinesApi::class)
fun artistBackdrop(
    lifecycle: Lifecycle,
    scope: CoroutineScope,
    inputs: StateFlow<BackdropInputs>,
    phone: StateFlow<PhoneSession?>,
    log: (String) -> Unit,
    work: CoroutineContext = Dispatchers.Default,
): ArtistPhoto {
    var last: Want? = null
    var shown: Drawn? = null

    fun want(i: BackdropInputs, photos: Photos, s: PlayerState, p: PhoneTrack?, on: Boolean, revision: Long): Want? {
        if (!on) {
            last = null
            return null
        }
        val w = when (val feed = Variant.pick(s, p)) {
            is NpFeed.Own -> feed.state.track?.let { Want(photos, Photos.Ask.Track(it), "", i.w, i.h, revision) }
            is NpFeed.Phone -> {
                val t = feed.track
                val held = last?.takeIf { it.ask is Photos.Ask.Artist }
                if (t.artist.isEmpty() && held != null && (t.title.isEmpty() || t.title == held.title)) return held
                t.artist.takeIf { it.isNotEmpty() }?.let { Want(photos, Photos.Ask.Artist(it), t.title, i.w, i.h, revision) }
            }
            null -> null
        }
        last = w
        return w
    }

    suspend fun picture(w: Want?): NpPicture? {
        if (w == null) {
            shown = null
            return null
        }
        try {
            val ref = w.photos.ref(w.ask)
            if (ref == null) {
                shown = null
                return null
            }
            shown?.takeIf { it.ref.id == ref.id && it.ref.crc == ref.crc && it.w == w.w && it.h == w.h }?.let { return it.picture }
            val bytes = w.photos.bytes(ref, w.w, w.h)
            if (bytes == null) {
                shown = null
                return null
            }
            val opts = BitmapFactory.Options().apply { inPreferredConfig = configFor(Build.VERSION.SDK_INT, false) }
            val bmp = withContext(work) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }
            if (bmp == null) {
                log("photo ${ref.id}: not decoded")
                shown = null
                return null
            }
            return NpPicture(bmp.asImageBitmap()).also { shown = Drawn(ref, w.w, w.h, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("photo: $e")
            shown = null
            return null
        }
    }

    val shownPicture = inputs.flatMapLatest { i ->
        val photos = i.photos
        val player = i.player
        if (photos == null || player == null || i.safe || i.w <= 0 || i.h <= 0) {
            flowOf(null)
        } else {
            combine(player, phone, photos.on, photos.revision) { s, p, on, rev -> want(i, photos, s, p?.track, on, rev) }
        }
    }.flowWithLifecycle(lifecycle, Lifecycle.State.STARTED).distinctUntilChanged().mapLatest { picture(it) }
        .stateIn(scope, SharingStarted.Eagerly, null)
    return ArtistPhoto(shownPicture, { shown?.ref }) { last?.ask }
}
