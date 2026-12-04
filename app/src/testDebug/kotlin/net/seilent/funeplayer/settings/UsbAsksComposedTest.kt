package net.seilent.funeplayer.settings

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.api.Settings
import net.seilent.funekit.api.engine.Crossfeed
import net.seilent.funekit.api.engine.Output
import net.seilent.funekit.api.engine.Outputs
import net.seilent.funekit.api.engine.ReplayGain
import net.seilent.funekit.api.engine.Sound
import net.seilent.funekit.api.engine.Tube
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UsbAsksComposedTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val dac = DacInfo("/dev/bus/usb/005/002", VENDOR, PRODUCT, "Demo DAC", records = false, permission = false)
    private val usb = Sound(false, 0, ReplayGain.Off, 0f, Crossfeed.Off, WIDTH_OFF, Tube.Off, Output.Usb, null, null, null)
    private val asking = Outputs(listOf(Output.System, Output.Usb), dac = "Demo DAC", asks = true)

    @Test
    fun aGrantedUsbOutputNoLongerOfferedLogs() {
        val fake = frozenFake(FakeSet.Main)
        val refusing = object : Settings by fake.settings {
            override suspend fun update(sound: Sound) {
                throw IllegalArgumentException("output not offered")
            }
        }
        val a = CountingAsker(listOf(dac))
        val logs = mutableListOf<String>()
        var asks: UsbAsks? = null
        rule.setContent { asks = rememberUsbAsks(refusing, true, a, { logs += it }) { b -> runBlocking { b() } } }
        rule.waitForIdle()
        val u = requireNotNull(asks)
        rule.runOnIdle { u.tap(usb, asking) }
        assertEquals(listOf(dac.name), a.usbAsks)
        a.dacs = listOf(dac.copy(permission = true))
        rule.runOnIdle { u.answered(dac.name, true) }
        assertEquals(listOf("usb output: output not offered"), logs)
    }

    private companion object {
        const val VENDOR = 0x5555
        const val PRODUCT = 0x5678
        const val WIDTH_OFF = 100
    }
}
