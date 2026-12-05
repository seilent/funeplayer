package net.seilent.funeplayer.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class UsbGranted : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val name = intent.getStringExtra(NAME) ?: return
        val app = context.applicationContext
        val pending = goAsync()
        Thread({
            try {
                Engines.of(app).usbGranted(name)
            } finally {
                pending.finish()
            }
        }, THREAD).start()
    }

    companion object {
        const val NAME = "name"
        private const val THREAD = "fp-granted"
    }
}
