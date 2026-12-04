package net.seilent.funeplayer

import android.content.Intent
import android.os.Looper
import net.seilent.funeplayer.widget.CoverSeamRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SaverLandTest {
    @get:Rule
    val seams = CoverSeamRule()

    private val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

    @Test
    fun aScreenOffAndAPauseEachLandTheSaver() {
        val c = Robolectric.buildActivity(MainActivity::class.java, launcher).create().start().resume()
        shadowOf(Looper.getMainLooper()).idle()
        val a = c.get()
        var lands = 0
        val was = a.saverKeys.onLand
        a.saverKeys.onLand = {
            lands++
            was?.invoke()
        }
        RuntimeEnvironment.getApplication().sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("a screen off lands the saver", 1, lands)
        c.pause()
        assertEquals("a pause lands the saver", 2, lands)
        c.stop().destroy()
    }
}
