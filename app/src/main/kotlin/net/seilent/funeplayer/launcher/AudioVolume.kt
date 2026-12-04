package net.seilent.funeplayer.launcher

import android.content.Context
import android.media.AudioManager
import net.seilent.funeplayer.ui.music.StreamVolume

class AudioVolume(context: Context) : StreamVolume {
    private val audio = context.getSystemService(AudioManager::class.java)

    override fun index(): Int = audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0

    override fun max(): Int = audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 0

    override fun adjust(direction: Int, flags: Int) {
        audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, flags)
    }

    override fun set(index: Int, flags: Int) {
        audio?.setStreamVolume(AudioManager.STREAM_MUSIC, index, flags)
    }
}
