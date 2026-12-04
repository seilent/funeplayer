package net.seilent.funeplayer.nowplaying

import android.service.notification.NotificationListenerService

class Listener : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        NowPlaying.start(this)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (!NowPlaying.granted(this)) NowPlaying.stop()
    }
}
