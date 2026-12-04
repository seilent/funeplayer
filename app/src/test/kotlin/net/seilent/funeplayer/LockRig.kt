package net.seilent.funeplayer

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import org.junit.rules.ExternalResource
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowLog

class FakeKeyguard(override var locked: Boolean = false, override var secure: Boolean = false) : Keyguard {
    val asks = mutableListOf<(Dismissal) -> Unit>()

    override fun dismiss(activity: Activity, done: (Dismissal) -> Unit) {
        asks += done
    }

    fun answer(r: Dismissal) = asks.removeAt(0)(r)
}

class LockSeamRule : ExternalResource() {
    private val of = Keyguard.of

    override fun after() {
        Keyguard.of = of
        (RuntimeEnvironment.getApplication() as FuneApp).resumed = Resumed.None
    }
}

fun lockLogs(): List<String> = ShadowLog.getLogsForTag("fp-lock").map { it.msg }

fun content(a: Activity): Bitmap {
    val v = a.findViewById<View>(android.R.id.content)
    val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
    v.draw(Canvas(b))
    return b
}
