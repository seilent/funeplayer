package net.seilent.funeplayer.engine

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class FuneService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        val engine = Engines.of(this)
        scope.launch {
            engine.state.map { it.playing }.distinctUntilChanged().filter { it }.collect {
                runCatching { startService(Intent(this@FuneService, PlaybackService::class.java)) }.onFailure { Log.w(TAG, "playback service start", it) }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = Engines.of(this).binder

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "fp-player"
    }
}
