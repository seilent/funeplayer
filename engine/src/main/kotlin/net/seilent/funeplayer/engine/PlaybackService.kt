package net.seilent.funeplayer.engine

import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executor

@OptIn(markerClass = [UnstableApi::class])
class PlaybackService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    private var engine: FuneEngine? = null

    override fun onCreate() {
        super.onCreate()
        setForegroundServiceTimeoutMs(FOREGROUND_MS)
        val main = Handler(mainLooper)
        val engine = Engines.of(this).also { this.engine = it }
        val player = EnginePlayer(this, mainLooper, engine, Executor { main.post(it) }.asCoroutineDispatcher(), Dispatchers.IO) { engine.clearPreference() }
        session = MediaLibrarySession.Builder(this, player, Library(player)).build().also { addSession(it) }
        running = true
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onDestroy() {
        running = false
        session?.let {
            it.player.release()
            it.release()
        }
        session = null
        engine?.let {
            it.clearPreference()
            it.releaseDac()
        }
        super.onDestroy()
    }

    private class Library(private val player: EnginePlayer) : MediaLibrarySession.Callback {
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = player.resumption()

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(
            if (params?.isRecent == true) LibraryResult.ofItem(ROOT, params) else LibraryResult.ofError<MediaItem>(SessionError.ERROR_NOT_SUPPORTED),
        )

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            if (parentId == RECENT) player.recent(params) else Futures.immediateFuture(LibraryResult.ofError<ImmutableList<MediaItem>>(SessionError.ERROR_BAD_VALUE))
    }

    companion object {
        const val FOREGROUND_MS = 600_000L

        @Volatile
        var running = false

        private const val RECENT = "recent"
        private val ROOT: MediaItem = MediaItem.Builder()
            .setMediaId(RECENT)
            .setMediaMetadata(MediaMetadata.Builder().setIsBrowsable(true).setIsPlayable(false).build())
            .build()
    }
}
