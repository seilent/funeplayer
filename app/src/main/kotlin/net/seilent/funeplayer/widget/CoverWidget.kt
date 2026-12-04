package net.seilent.funeplayer.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import net.seilent.funeplayer.engine.Engines
import net.seilent.funeplayer.engine.PlaybackIntents
import net.seilent.funeplayer.engine.PlaybackService
import net.seilent.funeplayer.wire.Call

enum class PauseWay { Redraw, Forward, Post }

class CoverWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val r = goAsync()
        CoverPush.request(context, ids, true) { r?.finish() }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        if (options.containsKey(VISIBLE)) Log.i(TAG, "cover widget $id visible ${options.getBoolean(VISIBLE)}")
        val r = goAsync()
        CoverPush.request(context, intArrayOf(id), true) { r?.finish() }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != PAUSE) return super.onReceive(context, intent)
        val r = goAsync()
        paused(context) { r?.finish() }
    }

    override fun onDeleted(context: Context, ids: IntArray) = CoverPush.drop(context, ids)

    override fun onDisabled(context: Context) = CoverPush.stop()

    companion object {
        const val PAUSE = "net.seilent.funeplayer.widget.PAUSE"
        private const val TAG = "fp-player"
        private const val VISIBLE = "visible"
        private const val PAUSE_CODE = 127
        private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        fun pause(context: Context): PendingIntent =
            PendingIntent.getBroadcast(context, PAUSE_CODE, Intent(PAUSE).setComponent(ComponentName(context, CoverWidget::class.java)), FLAGS)

        fun paused(context: Context, done: () -> Unit) {
            val ids = CoverPush.ids(context)
            val e = Engines.current()
            val way = pauseWay(e != null, PlaybackService.running) { forward(context) }
            if (way != PauseWay.Post || e == null) return CoverPush.request(context, ids, false, done)
            CoverPush.run(context, { e.call(Call.Pause) }) { CoverPush.request(context, ids, false, done) }
        }

        fun pauseWay(engine: Boolean, running: Boolean, forward: () -> Boolean): PauseWay = when {
            !engine -> PauseWay.Redraw
            running && forward() -> PauseWay.Forward
            else -> PauseWay.Post
        }

        internal fun forward(context: Context): Boolean {
            val ok = try {
                context.startService(PlaybackIntents.pauseForward(context)) != null
            } catch (e: RuntimeException) {
                Log.w(TAG, "cover pause forward refused, pause posted", e)
                return false
            }
            if (!ok) Log.w(TAG, "cover pause forward found no service, pause posted")
            return ok
        }
    }
}
