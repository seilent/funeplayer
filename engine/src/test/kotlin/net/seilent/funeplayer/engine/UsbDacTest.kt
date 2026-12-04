package net.seilent.funeplayer.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UsbDacTest {
    private class FakeConn(private val port: FakePort, private val name: String) : UsbConn {
        override val fd: Int = 42

        override fun raw(): ByteArray? = port.raw

        override fun serial(): String = port.serial

        override fun claim(iface: Int, force: Boolean): Boolean {
            port.calls += "claim $iface${if (force) " force" else ""}"
            port.flagAtClaim.add(UsbClaim.on)
            return iface !in port.refuse
        }

        override fun release(iface: Int): Boolean {
            port.calls += "release $iface"
            return iface !in port.refuseRelease
        }

        override fun close() {
            port.calls += "close $name"
        }
    }

    private class FakePort : UsbPort {
        val list = mutableListOf<UsbDev>()
        val granted = mutableSetOf<String>()
        val calls = mutableListOf<String>()
        val refuse = mutableSetOf<Int>()
        val refuseRelease = mutableSetOf<Int>()
        val flagAtClaim = mutableListOf<Boolean>()
        var raw: ByteArray? = byteArrayOf(18, 1)
        var serial = "S1"
        val outputs = mutableMapOf<String, Int>()

        override fun devices(): List<UsbDev> = list

        override fun outputOf(product: String?): Int = outputs[product] ?: -1

        override fun hasPermission(name: String): Boolean = name in granted

        override fun open(name: String): UsbConn? {
            calls += "open $name"
            return FakeConn(this, name)
        }
    }

    private class FakeWake : Wake {
        var held = false
        var acquires = 0

        override fun acquire(timeoutMs: Long) {
            held = true
            acquires++
        }

        override fun release() {
            held = false
        }
    }

    private val capture = UsbDev(
        "/dev/bus/usb/001/002", 0x1234, 0x5678, "DAC",
        listOf(UsbIf(0, AUDIO, 1, false), UsbIf(1, AUDIO, 2, true), UsbIf(2, AUDIO, 2, false), UsbIf(3, AUDIO, 3, false)),
    )
    private val keyboard = UsbDev("/dev/bus/usb/001/003", 1, 2, "Keys", listOf(UsbIf(0, 3, 1, false)))

    private fun dac(port: FakePort = FakePort(), wake: FakeWake = FakeWake(), offered: () -> Boolean = { true }): Triple<UsbDac, FakePort, FakeWake> {
        UsbClaim.on = false
        return Triple(UsbDac(port, wake, offered), port, wake)
    }

    @Test
    fun onlyAStreamingInterfaceWithAnIsoOutCountsAndAttachAndDetachClaimNothing() {
        val (d, port, _) = dac()
        val gone = mutableListOf<String>()
        var attached = 0
        d.onAttached = { attached++ }
        d.onGone = { gone += it }
        assertTrue(UsbDac.isDac(capture))
        assertFalse(UsbDac.isDac(keyboard))
        d.attach(keyboard)
        assertEquals(emptyList<String>(), d.names())
        d.attach(capture)
        assertEquals(listOf(capture.name), d.names())
        assertEquals(1, attached)
        d.detach(capture.name)
        assertEquals(emptyList<String>(), d.names())
        assertEquals(listOf(capture.name), gone)
        assertEquals(emptyList<String>(), port.calls)
    }

    @Test
    fun aProbeOpensReadsAndClosesWithNoClaimAndWithoutPermissionAnswersNoPermission() {
        val (d, port, _) = dac()
        d.attach(capture)
        assertEquals(UsbDac.NO_PERMISSION, d.probe().why)
        assertEquals(emptyList<String>(), port.calls)
        port.granted += capture.name
        val a = d.probe()
        assertEquals("", a.why)
        assertEquals(0x1234, a.vendor)
        assertEquals("S1", a.serial)
        assertArrayEquals(byteArrayOf(18, 1), a.desc)
        assertEquals(listOf("open ${capture.name}", "close ${capture.name}"), port.calls)
    }

    @Test
    fun aProbeAndAHoldNotOfferedOpenNothingAndAnswerUsbDirectNotOffered() {
        var on = true
        val (d, port, wake) = dac(offered = { on })
        port.granted += capture.name
        d.attach(capture)
        assertEquals("", d.probe().why)
        port.calls.clear()
        on = false
        assertEquals("a probe not offered answers its word", UsbDac.NOT_OFFERED, d.probe().why)
        assertEquals("a hold not offered answers its word", UsbDac.NOT_OFFERED, d.hold().why)
        assertEquals("nothing opened while not offered", emptyList<String>(), port.calls)
        assertFalse(UsbClaim.on)
        assertFalse(wake.held)
        on = true
        assertEquals("", d.hold().why)
        assertEquals(listOf("open ${capture.name}", "claim 0 force", "claim 1 force", "claim 2 force", "claim 3 force"), port.calls)
        assertTrue(UsbClaim.on)
    }

    @Test
    fun theNotOfferedWordIsTheCoresWord() {
        val word = Regex("kNotOffered\\[\\] = \"([^\"]*)\"").find(File(DAC_HEADER).readText())?.groupValues?.get(1)
        assertEquals(word, UsbDac.NOT_OFFERED)
    }

    @Test
    fun aHoldClaimsEveryAudioInterfaceControlFirstWithForceAndTheFlagBeforeTheFirstClaim() {
        val (d, port, _) = dac()
        port.granted += capture.name
        d.attach(capture)
        val a = d.hold()
        assertEquals("", a.why)
        assertEquals(42, a.fd)
        assertArrayEquals(intArrayOf(0, 1, 2, 3), a.ifaces)
        assertEquals(listOf("open ${capture.name}", "claim 0 force", "claim 1 force", "claim 2 force", "claim 3 force"), port.calls)
        assertTrue(port.flagAtClaim.all { it })
        assertTrue(UsbClaim.on)
    }

    @Test
    fun aReleaseAnswersTheUsbOutputAndroidListsForTheDacByItsProductName() {
        val (d, port, _) = dac()
        port.granted += capture.name
        d.attach(capture)
        d.hold()
        assertEquals(-1, d.release(capture.name))
        port.outputs["DAC"] = 12
        d.hold()
        assertEquals(12, d.release(capture.name))
        assertEquals(-1, d.release(capture.name))
    }

    @Test
    fun aReleaseGoesStreamingAndMidiFirstControlLastThenCloses() {
        val (d, port, _) = dac()
        port.granted += capture.name
        d.attach(capture)
        d.hold()
        port.calls.clear()
        d.release(capture.name)
        assertEquals(listOf("release 3", "release 2", "release 1", "release 0", "close ${capture.name}"), port.calls)
        assertFalse(UsbClaim.on)
        d.hold()
        port.calls.clear()
        port.refuseRelease += setOf(1, 2, 3)
        d.closed(capture.name)
        assertEquals(listOf("release 3", "release 2", "release 1", "release 0", "close ${capture.name}"), port.calls)
        assertFalse(UsbClaim.on)
    }

    @Test
    fun aClaimFailingOnInterfaceTwoReleasesOneAndZeroAndIsRefused() {
        val (d, port, _) = dac()
        port.granted += capture.name
        port.refuse += 2
        d.attach(capture)
        assertEquals(UsbDac.DAC_ERROR, d.hold().why)
        assertEquals(
            listOf("open ${capture.name}", "claim 0 force", "claim 1 force", "claim 2 force", "release 1", "release 0", "close ${capture.name}"),
            port.calls,
        )
        assertFalse(UsbClaim.on)
    }

    @Test
    fun aHoldWhoseNativeHalfFailsIsClosedInTheReleaseOrder() {
        val (d, port, _) = dac()
        port.granted += capture.name
        d.attach(capture)
        d.hold()
        port.calls.clear()
        d.closed(capture.name)
        assertEquals(listOf("release 3", "release 2", "release 1", "release 0", "close ${capture.name}"), port.calls)
        assertFalse(UsbClaim.on)
    }

    @Test
    fun aReattachTriesTheControlInterfaceUnforcedAndReleasesOnlyWhatItGot() {
        val (d, port, _) = dac()
        port.granted += capture.name
        port.list += capture
        d.start()
        d.reattach()
        assertEquals(listOf("open ${capture.name}", "claim 0", "release 0", "close ${capture.name}"), port.calls)
        port.calls.clear()
        port.refuse += 0
        d.reattach()
        assertEquals(listOf("open ${capture.name}", "claim 0", "close ${capture.name}"), port.calls)
        assertTrue(port.calls.none { it.endsWith("force") })
    }

    @Test
    fun aReattachAnswersTheDacItHandedBack() {
        val (d, port, _) = dac()
        port.granted += capture.name
        port.list += capture
        d.start()
        assertEquals(capture.name, d.reattach())
        port.refuse += 0
        assertEquals("", d.reattach())
    }

    @Test
    fun theWakeLockFollowsUsbPlayAndTheHeldDac() {
        val (d, port, wake) = dac()
        port.granted += capture.name
        d.attach(capture)
        d.session(playing = true, usb = true)
        assertTrue(wake.held)
        d.hold()
        d.session(playing = false, usb = true)
        assertTrue(wake.held)
        d.refresh()
        assertEquals(2, wake.acquires)
        d.release(capture.name)
        assertFalse(wake.held)
        d.session(playing = true, usb = true)
        d.hold()
        d.session(playing = false, usb = true)
        d.closed(capture.name)
        assertFalse(wake.held)
        d.session(playing = true, usb = false)
        assertFalse(wake.held)
    }

    @Test
    fun aRefusedOrHeldNameIsNotClaimedAndALeakDropsTheWakeWant() {
        val (d, port, wake) = dac()
        port.granted += capture.name
        d.attach(capture)
        assertEquals(UsbDac.DAC_ERROR, d.hold(listOf(capture.name)).why)
        assertEquals(emptyList<String>(), port.calls)
        assertEquals("", d.hold().why)
        port.calls.clear()
        assertEquals(UsbDac.DAC_ERROR, d.hold().why)
        assertEquals(emptyList<String>(), port.calls)
        assertTrue(wake.held && UsbClaim.on)
        d.leaked(capture.name)
        assertFalse(wake.held || UsbClaim.on)
        assertEquals(emptyList<String>(), port.calls)
    }

    @Test
    fun theServiceAsksTheForegroundTimeoutAtItsCreateAndItCoversTheIdleRelease() {
        assertEquals(600_000L, PlaybackService.FOREGROUND_MS)
        assertTrue(PlaybackService.FOREGROUND_MS >= DAC_IDLE_MS)
        val src = File(SERVICE).readText()
        val create = src.substringAfter("override fun onCreate()").substringBefore("override fun ")
        assertTrue(create.contains("setForegroundServiceTimeoutMs(FOREGROUND_MS)"))
    }

    private companion object {
        const val AUDIO = 1
        const val DAC_IDLE_MS = 60_000L
        const val SERVICE = "src/main/kotlin/net/seilent/funeplayer/engine/PlaybackService.kt"
        const val DAC_HEADER = "android/usb/usb_dac.h"
    }
}
