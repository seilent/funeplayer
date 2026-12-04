package net.seilent.funeplayer.engine

import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioMixerAttributes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BitPerfectTest {
    private class FakeMixers(override val available: Boolean = true) : Mixers {
        val devices = mutableListOf(MixerDevice(SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER), MixerDevice(USB, AudioDeviceInfo.TYPE_USB_DEVICE))
        val routes = mutableListOf(MixerDevice(USB, AudioDeviceInfo.TYPE_USB_DEVICE))
        val entries = mutableMapOf<Int, List<Mixer>>()
        val prefs = mutableMapOf<Int, Mixer>()
        var readBack: Mixer? = null
        var getThrows = false
        val calls = mutableListOf<String>()

        override fun outputs(): List<MixerDevice> = devices.also { calls += "outputs" }

        override fun routed(): List<MixerDevice> = routes.also { calls += "routed" }

        override fun supported(device: Int): List<Mixer> = entries[device].orEmpty().also { calls += "supported $device" }

        override fun set(device: Int, mixer: Mixer): Boolean {
            calls += "set $device"
            prefs[device] = mixer
            return true
        }

        override fun get(device: Int): Mixer? {
            calls += "get $device"
            check(!getThrows) { "get failed" }
            return readBack ?: prefs[device]
        }

        override fun clear(device: Int) {
            calls += "clear $device"
            prefs.remove(device)
        }

        fun sets() = calls.count { it.startsWith("set ") }

        fun clears() = calls.filter { it.startsWith("clear ") }
    }

    private fun perfect(encoding: Int, rate: Int = RATE, channels: Int = 2) =
        Mixer(AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT, encoding, rate, AudioFormat.CHANNEL_OUT_STEREO, channels)

    private fun mixed(encoding: Int) = Mixer(AudioMixerAttributes.MIXER_BEHAVIOR_DEFAULT, encoding, RATE, AudioFormat.CHANNEL_OUT_STEREO, 2)

    private fun bitPerfect(m: Mixers, allowed: () -> Boolean = { true }) = BitPerfect(m, allowed) {}

    @Test
    fun eachDepthTakesTheNarrowestBitPerfectEntryThatHoldsIt() {
        val m = FakeMixers()
        m.entries[USB] = listOf(
            mixed(AudioFormat.ENCODING_PCM_16BIT), perfect(AudioFormat.ENCODING_PCM_32BIT), perfect(AudioFormat.ENCODING_PCM_24BIT_PACKED),
            perfect(AudioFormat.ENCODING_PCM_16BIT), perfect(AudioFormat.ENCODING_PCM_16BIT, RATE, 1),
        )
        val b = bitPerfect(m)
        assertEquals(RouteAnswer(true, RouteEnc.I16, USB, RouteFmt(RouteEnc.I16, RATE, 2)), b.request(RATE, 16, 2))
        assertEquals(RouteAnswer(true, RouteEnc.I24Packed, USB, RouteFmt(RouteEnc.I24Packed, RATE, 2)), b.request(RATE, 24, 2))
        assertEquals(RouteAnswer(true, RouteEnc.I32, USB, RouteFmt(RouteEnc.I32, RATE, 2)), b.request(RATE, 32, 2))
        assertEquals(RouteAnswer(true, RouteEnc.I16, USB, RouteFmt(RouteEnc.I16, RATE, 1)), b.request(RATE, 16, 1))
        m.entries[USB] = listOf(mixed(AudioFormat.ENCODING_PCM_16BIT), perfect(AudioFormat.ENCODING_PCM_32BIT), perfect(AudioFormat.ENCODING_PCM_24BIT_PACKED))
        assertEquals(RouteEnc.I24Packed, b.request(RATE, 16, 2)?.enc)
        m.entries[USB] = listOf(perfect(AudioFormat.ENCODING_PCM_32BIT))
        assertEquals(RouteEnc.I32, b.request(RATE, 24, 2)?.enc)
        assertEquals(RouteEnc.I32, b.request(RATE, 16, 2)?.enc)
    }

    @Test
    fun noUsbOutputRoutedForMediaIsRefused() {
        val m = FakeMixers()
        m.entries[USB] = listOf(perfect(AudioFormat.ENCODING_PCM_16BIT))
        m.routes.clear()
        m.routes += MixerDevice(SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        assertNull(bitPerfect(m).request(RATE, 16, 2))
        assertEquals(0, m.sets())
        m.routes += MixerDevice(HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET)
        m.entries[HEADSET] = listOf(perfect(AudioFormat.ENCODING_PCM_16BIT))
        assertEquals(HEADSET, bitPerfect(m).request(RATE, 16, 2)?.device)
    }

    @Test
    fun aRateTheDeviceDoesNotListClearsOursAndPlaysThroughTheMixer() {
        val m = FakeMixers()
        m.entries[USB] = listOf(perfect(AudioFormat.ENCODING_PCM_16BIT))
        val b = bitPerfect(m)
        assertEquals(RouteEnc.I16, b.request(RATE, 16, 2)?.enc)
        assertEquals(RouteAnswer.MIXER, b.request(OTHER_RATE, 16, 2))
        assertEquals(listOf("clear $USB"), m.clears())
        assertTrue(m.prefs.isEmpty())
    }

    @Test
    fun aReadBackThatDiffersClearsAndPlaysThroughTheMixer() {
        val m = FakeMixers()
        m.entries[USB] = listOf(perfect(AudioFormat.ENCODING_PCM_16BIT))
        m.readBack = perfect(AudioFormat.ENCODING_PCM_32BIT)
        assertEquals(RouteAnswer.MIXER, bitPerfect(m).request(RATE, 16, 2))
        assertEquals(1, m.sets())
        assertEquals(listOf("clear $USB"), m.clears())
    }

    @Test
    fun anEqualPreferenceSetByAnotherAppIsSetAgainAndOursIsNot() {
        val m = FakeMixers()
        val p = perfect(AudioFormat.ENCODING_PCM_24BIT_PACKED)
        m.entries[USB] = listOf(p)
        m.prefs[USB] = p
        val b = bitPerfect(m)
        assertEquals(RouteEnc.I24Packed, b.request(RATE, 24, 2)?.enc)
        assertEquals(1, m.sets())
        assertEquals(RouteEnc.I24Packed, b.request(RATE, 24, 2)?.enc)
        assertEquals(1, m.sets())
        b.clear()
        assertEquals(RouteEnc.I24Packed, b.request(RATE, 24, 2)?.enc)
        assertEquals(2, m.sets())
    }

    @Test
    fun aClearWithNothingHeldClearsEveryOutputHoldingAPreference() {
        val m = FakeMixers()
        m.prefs[USB] = perfect(AudioFormat.ENCODING_PCM_16BIT)
        bitPerfect(m).clear()
        assertEquals(listOf("clear $USB"), m.clears())
        val b = bitPerfect(m)
        m.entries[USB] = listOf(perfect(AudioFormat.ENCODING_PCM_16BIT))
        b.request(RATE, 16, 2)
        m.prefs[SPEAKER] = perfect(AudioFormat.ENCODING_PCM_16BIT)
        m.calls.clear()
        b.clear()
        assertEquals(listOf("clear $USB"), m.clears())
        assertFalse(m.calls.contains("outputs"))
    }

    @Test
    fun belowApi34ARequestIsRefusedAndNothingIsCalled() {
        val m = FakeMixers(available = false)
        val b = bitPerfect(m)
        assertNull(b.request(RATE, 16, 2))
        b.clear()
        assertFalse(b.offered())
        assertTrue(m.calls.isEmpty())
    }

    @Test
    fun aThrowingCallReleasesWhatWasSetAndRethrows() {
        val m = FakeMixers()
        m.entries[USB] = listOf(perfect(AudioFormat.ENCODING_PCM_16BIT))
        m.getThrows = true
        val b = bitPerfect(m)
        assertTrue(runCatching { b.request(RATE, 16, 2) }.exceptionOrNull() is IllegalStateException)
        assertEquals(listOf("clear $USB"), m.clears())
        m.getThrows = false
        assertEquals(RouteEnc.I16, b.request(RATE, 16, 2)?.enc)
        assertEquals(2, m.sets())
    }

    @Test
    fun offeredFollowsTheRoutedUsbOutputAndIsHiddenInRelease() {
        val m = FakeMixers()
        m.entries[USB] = listOf(mixed(AudioFormat.ENCODING_PCM_16BIT))
        assertFalse(bitPerfect(m).offered())
        m.entries[USB] = listOf(mixed(AudioFormat.ENCODING_PCM_16BIT), perfect(AudioFormat.ENCODING_PCM_32BIT))
        assertTrue(bitPerfect(m).offered())
        assertFalse(bitPerfect(m) { false }.offered())
        m.routes.clear()
        assertFalse(bitPerfect(m).offered())
    }

    @Test
    fun anOfferTurnedOffAnswersTheMixerReleasesOursAndHidesTheMode() {
        val m = FakeMixers()
        m.entries[USB] = listOf(perfect(AudioFormat.ENCODING_PCM_16BIT))
        var on = true
        val b = bitPerfect(m) { on }
        assertEquals(RouteEnc.I16, b.request(RATE, 16, 2)?.enc)
        assertEquals(1, m.sets())
        assertTrue(b.offered())
        on = false
        assertEquals("not offered answers the mixer", RouteAnswer.MIXER, b.request(RATE, 16, 2))
        assertEquals(listOf("clear $USB"), m.clears())
        assertFalse("offered() false after the turn", b.offered())
        on = true
        assertEquals(RouteEnc.I16, b.request(RATE, 16, 2)?.enc)
        assertEquals(2, m.sets())
    }

    private companion object {
        const val SPEAKER = 2
        const val USB = 5
        const val HEADSET = 9
        const val RATE = 48000
        const val OTHER_RATE = 96000
    }
}
