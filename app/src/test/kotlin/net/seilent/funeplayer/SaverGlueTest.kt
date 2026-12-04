package net.seilent.funeplayer

import android.content.Intent
import android.os.BatteryManager
import android.provider.Settings
import android.view.KeyEvent
import android.view.Window
import net.seilent.funekit.kit.stack.InputGate
import net.seilent.funekit.screens.host.IdleClock
import net.seilent.funeplayer.launcher.ui.SaverKeys
import net.seilent.funeplayer.launcher.ui.offAfter
import net.seilent.funeplayer.launcher.ui.plugged
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SaverGlueTest {
    private val calls = mutableListOf<String>()
    private val cb = Proxy.newProxyInstance(Window.Callback::class.java.classLoader, arrayOf(Window.Callback::class.java)) { _, m, _ ->
        calls += m.name
        if (m.returnType == java.lang.Boolean.TYPE) false else null
    } as Window.Callback

    @Test
    fun theClockSeesEveryKeyBeforeTheSaverEatsIt() {
        val idle = IdleClock(0L)
        idle.resumed(true, 0L)
        val eaten = mutableListOf<Int>()
        val keys = SaverKeys().also {
            it.onKey = { e ->
                eaten += e.action
                true
            }
        }
        val w = gated(cb, InputGate(), idle, keys)
        assertTrue(w.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        assertTrue("the clock holds the eaten down", idle.held)
        assertTrue(w.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
        assertFalse("the eaten up still frees the hold", idle.held)
        assertEquals(listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP), eaten)
        assertFalse("an eaten key reaches no window", "dispatchKeyEvent" in calls)
        keys.onKey = { false }
        w.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP))
        assertTrue("a passed key goes on", "dispatchKeyEvent" in calls)
    }

    @Test
    fun aLandGoesToTheHostThatFilledTheHolder() {
        var lands = 0
        val keys = SaverKeys()
        keys.land()
        keys.onLand = { lands++ }
        keys.land()
        assertEquals(1, lands)
        assertFalse(keys.key(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
    }

    @Test
    fun thePlugTypeIsTheBatteryIntentsPluggedExtra() {
        assertEquals(0, plugged(null))
        assertEquals(0, plugged(Intent(Intent.ACTION_BATTERY_CHANGED)))
        val i = Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_WIRELESS)
        assertEquals(BatteryManager.BATTERY_PLUGGED_WIRELESS, plugged(i))
    }

    @Test
    fun theScreenTimeoutReadsAsMsAndItsNeverValueAsNone() {
        val c = RuntimeEnvironment.getApplication()
        Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, TIMEOUT)
        assertEquals(TIMEOUT.toLong(), offAfter(c))
        Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, Int.MAX_VALUE)
        assertEquals(0L, offAfter(c))
    }

    private companion object {
        const val TIMEOUT = 60_000
    }
}
