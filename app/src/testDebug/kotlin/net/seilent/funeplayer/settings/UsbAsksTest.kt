package net.seilent.funeplayer.settings

import net.seilent.funekit.api.engine.Crossfeed
import net.seilent.funekit.api.engine.Output
import net.seilent.funekit.api.engine.Outputs
import net.seilent.funekit.api.engine.ReplayGain
import net.seilent.funekit.api.engine.Sound
import net.seilent.funekit.api.engine.Tube
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

class CountingAsker(var dacs: List<DacInfo>, var held: Boolean = false) : UsbAsker {
    val usbAsks = mutableListOf<String>()
    var micAsks = 0

    override fun dacs(): List<DacInfo> = dacs

    override fun usb(name: String) {
        usbAsks += name
    }

    override fun mic() {
        micAsks++
    }

    override fun micHeld(): Boolean = held
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UsbAsksTest {
    private val rec = DacInfo("/dev/bus/usb/001/002", VENDOR, PRODUCT, "Demo DAC", records = true, permission = false)
    private val plain = rec.copy(records = false)
    private val usb = Sound(false, 0, ReplayGain.Off, 0f, Crossfeed.Off, WIDTH_OFF, Tube.Off, Output.Usb, null, null, null)
    private val asking = Outputs(listOf(Output.System, Output.Usb), dac = "Demo DAC", asks = true)
    private val ctx get() = RuntimeEnvironment.getApplication()

    @Test
    fun aTapAsksTheMicrophoneFirstForADacThatRecordsAndWasNeverAsked() {
        assertEquals(AskStep.Mic, askStep(rec, micHeld = false, micAsked = false, denied = false, auto = false, askedThisAttach = false))
        assertEquals(AskStep.Usb, askStep(rec, micHeld = false, micAsked = true, denied = false, auto = false, askedThisAttach = false))
        assertEquals(AskStep.Usb, askStep(rec, micHeld = true, micAsked = false, denied = false, auto = false, askedThisAttach = false))
        assertEquals(AskStep.Usb, askStep(plain, micHeld = false, micAsked = false, denied = false, auto = false, askedThisAttach = false))
        assertEquals(AskStep.Update, askStep(null, micHeld = false, micAsked = false, denied = false, auto = false, askedThisAttach = false))
        assertEquals(AskStep.Usb, askStep(plain, micHeld = false, micAsked = false, denied = true, auto = false, askedThisAttach = true))
    }

    @Test
    fun aResumeAsksOnlyTheUsbPermissionOncePerAttachAndNeverAfterADenial() {
        assertEquals(AskStep.Usb, askStep(rec, micHeld = false, micAsked = false, denied = false, auto = true, askedThisAttach = false))
        assertEquals(AskStep.None, askStep(rec, micHeld = false, micAsked = false, denied = true, auto = true, askedThisAttach = false))
        assertEquals(AskStep.None, askStep(rec, micHeld = false, micAsked = false, denied = false, auto = true, askedThisAttach = true))
        assertEquals(AskStep.None, askStep(null, micHeld = false, micAsked = false, denied = false, auto = true, askedThisAttach = false))
    }

    @Test
    fun resumesOfOneAttachAskOnceAndANewAttachAsksAgain() {
        val a = CountingAsker(listOf(rec))
        var clock = 0L
        val asks = UsbAsks(ctx, a, {}) { clock }
        asks.resume(usb, asking)
        assertEquals(listOf(rec.name), a.usbAsks)
        assertEquals(0, a.micAsks)
        asks.answered(rec.name, false)
        clock += ASK_WAIT
        asks.resume(usb, asking)
        assertEquals("a kept denial asks nothing", 1, a.usbAsks.size)
        val again = rec.copy(name = "/dev/bus/usb/001/003", vendor = OTHER)
        a.dacs = listOf(again)
        asks.resume(usb, asking)
        assertEquals(listOf(rec.name, again.name), a.usbAsks)
        clock += ASK_WAIT
        asks.answered(again.name, true)
        asks.resume(usb, asking)
        assertEquals("the same attach asks once", 2, a.usbAsks.size)
        assertEquals(0, a.micAsks)
    }

    @Test
    fun aTapDropsAKeptDenialAndAsksTheMicrophoneThenTheUsbPermission() {
        val a = CountingAsker(listOf(rec))
        val sent = mutableListOf<Sound>()
        val asks = UsbAsks(ctx, a, { sent += it }) { 0L }
        asks.resume(usb, asking)
        asks.answered(rec.name, false)
        asks.tap(usb, asking)
        assertEquals(1, a.micAsks)
        assertEquals(1, a.usbAsks.size)
        asks.micAnswered()
        assertEquals(2, a.usbAsks.size)
        a.dacs = listOf(rec.copy(permission = true))
        asks.answered(rec.name, true)
        assertEquals(listOf(usb), sent)
        assertFalse(asks.micOff)
    }

    @Test
    fun aGrantSendsTheUpdateOnlyWhenTheDeviceHoldsThePermission() {
        val a = CountingAsker(listOf(plain.copy(name = "/dev/bus/usb/002/002", vendor = OTHER)))
        val sent = mutableListOf<Sound>()
        val asks = UsbAsks(ctx, a, { sent += it }) { 0L }
        asks.tap(usb, asking)
        asks.answered(a.dacs[0].name, true)
        assertTrue("granted but not held sends nothing", sent.isEmpty())
        asks.tap(usb, asking)
        a.dacs = listOf(a.dacs[0].copy(permission = true))
        asks.answered(a.dacs[0].name, true)
        assertEquals(listOf(usb), sent)
    }

    @Test
    fun aGrantThatAndroidWithholdsFromADacThatRecordsReadsAsMicrophoneOff() {
        val a = CountingAsker(listOf(rec.copy(name = "/dev/bus/usb/003/002", vendor = THIRD)), held = true)
        val asks = UsbAsks(ctx, a, {}) { 0L }
        asks.tap(usb, asking)
        asks.answered(a.dacs[0].name, true)
        assertTrue(asks.micOff)
    }

    @Test
    fun aLateAnswerForAnUnpluggedDacLeavesTheAskOfTheReplug() {
        val gone = plain.copy(name = "/dev/bus/usb/004/002", vendor = FOURTH)
        val a = CountingAsker(listOf(gone))
        val sent = mutableListOf<Sound>()
        val asks = UsbAsks(ctx, a, { sent += it }) { 0L }
        asks.tap(usb, asking)
        val replug = gone.copy(name = "/dev/bus/usb/004/003")
        a.dacs = listOf(replug)
        asks.tap(usb, asking)
        assertEquals(listOf(gone.name, replug.name), a.usbAsks)
        asks.answered(gone.name, false)
        a.dacs = listOf(replug.copy(permission = true))
        asks.answered(replug.name, true)
        assertEquals("the replug's grant still sends the update", listOf(usb), sent)
    }

    private companion object {
        const val VENDOR = 0x1234
        const val PRODUCT = 0x5678
        const val OTHER = 0x2222
        const val THIRD = 0x3333
        const val FOURTH = 0x4444
        const val WIDTH_OFF = 100
        const val ASK_WAIT = 60_001L
    }
}
