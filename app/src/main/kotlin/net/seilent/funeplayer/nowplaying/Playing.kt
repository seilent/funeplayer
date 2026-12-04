package net.seilent.funeplayer.nowplaying

import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState

class Art(val bitmap: Bitmap) {
    override fun equals(other: Any?) = other is Art && (other.bitmap === bitmap || other.bitmap.sameAs(bitmap))

    override fun hashCode() = bitmap.width * 31 + bitmap.height
}

data class Playing(
    val pkg: String,
    val title: String?,
    val artist: String?,
    val album: String?,
    val art: Art?,
    val duration: Long,
    val state: Int,
    val position: Long,
    val anchor: Long,
    val speed: Float,
    val actions: Long,
    val token: MediaSession.Token?,
) {
    val playing: Boolean get() = state == PlaybackState.STATE_PLAYING

    fun at(now: Long): Long {
        if (!playing || position < 0) return position
        val p = position + ((now - anchor) * speed).toLong()
        return if (duration > 0) p.coerceIn(0L, duration) else maxOf(p, 0L)
    }

    companion object {
        private val ARTS = listOf(MediaMetadata.METADATA_KEY_ART, MediaMetadata.METADATA_KEY_ALBUM_ART, MediaMetadata.METADATA_KEY_DISPLAY_ICON)

        fun bitmap(meta: MediaMetadata?): Bitmap? = meta?.let { m -> ARTS.firstNotNullOfOrNull { m.getBitmap(it) } }

        fun artOf(old: Art?, meta: MediaMetadata?): Art? {
            val b = bitmap(meta) ?: return null
            return if (old != null && (old.bitmap === b || old.bitmap.sameAs(b))) old else Art(b)
        }

        fun of(pkg: String, token: MediaSession.Token?, meta: MediaMetadata?, state: PlaybackState?, art: Art? = artOf(null, meta)) = Playing(
            pkg = pkg,
            title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE),
            artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
            album = meta?.getString(MediaMetadata.METADATA_KEY_ALBUM),
            art = art,
            duration = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L,
            state = state?.state ?: PlaybackState.STATE_NONE,
            position = state?.position ?: PlaybackState.PLAYBACK_POSITION_UNKNOWN,
            anchor = state?.lastPositionUpdateTime ?: 0L,
            speed = state?.playbackSpeed ?: 0f,
            actions = state?.actions ?: 0L,
            token = token,
        )
    }
}
