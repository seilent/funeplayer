package net.seilent.funeplayer.engine

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build
import androidx.annotation.RequiresApi

data class MixerDevice(val id: Int, val type: Int)

data class Mixer(val behavior: Int, val encoding: Int, val rate: Int, val mask: Int, val channels: Int)

interface Mixers {
    val available: Boolean

    fun outputs(): List<MixerDevice>

    fun routed(): List<MixerDevice>

    fun supported(device: Int): List<Mixer>

    fun set(device: Int, mixer: Mixer): Boolean

    fun get(device: Int): Mixer?

    fun clear(device: Int)
}

class BitPerfect(private val mixers: Mixers, private val allowed: () -> Boolean, private val log: (String) -> Unit) {
    private data class Held(val device: Int, val mixer: Mixer)

    private var held: Held? = null

    fun request(rate: Int, bits: Int, channels: Int): RouteAnswer? {
        if (!allowed()) {
            log("bit perfect: not offered")
            release()
            return RouteAnswer.MIXER
        }
        if (!mixers.available) {
            log("bit perfect: no mixer preference below api 34")
            return null
        }
        return try {
            choose(rate, bits, channels)
        } catch (t: Throwable) {
            release()
            throw t
        }
    }

    private fun choose(rate: Int, bits: Int, channels: Int): RouteAnswer? {
        val usb = usb()
        if (usb == null) {
            log("bit perfect: no usb output routed for media")
            release()
            return null
        }
        val pick = pick(usb.id, rate, bits, channels)
        if (pick == null) {
            log("bit perfect: no entry for $rate hz $bits bit $channels ch on device ${usb.id}")
            release()
            return RouteAnswer.MIXER
        }
        val want = Held(usb.id, pick)
        if (held != want) {
            release()
            if (!mixers.set(usb.id, pick)) {
                log("bit perfect: preference refused on device ${usb.id}")
                return RouteAnswer.MIXER
            }
            held = want
        }
        if (mixers.get(usb.id) != pick) {
            log("bit perfect: preference read back differs on device ${usb.id}")
            release()
            return RouteAnswer.MIXER
        }
        val enc = encOf(pick.encoding)
        return RouteAnswer(true, enc, usb.id, RouteFmt(enc, pick.rate, pick.channels))
    }

    fun clear() {
        if (!mixers.available) return
        if (held != null) return release()
        for (d in mixers.outputs()) if (mixers.get(d.id) != null) mixers.clear(d.id)
    }

    fun offered(): Boolean {
        if (!allowed() || !mixers.available) return false
        val usb = usb() ?: return false
        return mixers.supported(usb.id).any { it.behavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT }
    }

    private fun release() {
        val h = held ?: return
        held = null
        mixers.clear(h.device)
    }

    private fun usb(): MixerDevice? = mixers.routed().firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET }

    private fun pick(device: Int, rate: Int, bits: Int, channels: Int): Mixer? {
        val entries = mixers.supported(device).filter {
            it.behavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT && it.rate == rate && it.channels == channels
        }
        return holds(bits).firstNotNullOfOrNull { e -> entries.firstOrNull { it.encoding == e } }
    }

    private fun holds(bits: Int): List<Int> = when {
        bits <= BITS_16 -> listOf(AudioFormat.ENCODING_PCM_16BIT, AudioFormat.ENCODING_PCM_24BIT_PACKED, AudioFormat.ENCODING_PCM_32BIT)
        bits <= BITS_24 -> listOf(AudioFormat.ENCODING_PCM_24BIT_PACKED, AudioFormat.ENCODING_PCM_32BIT)
        else -> listOf(AudioFormat.ENCODING_PCM_32BIT)
    }

    private fun encOf(encoding: Int): RouteEnc = when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> RouteEnc.I16
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> RouteEnc.I24Packed
        else -> RouteEnc.I32
    }

    private companion object {
        const val BITS_16 = 16
        const val BITS_24 = 24
    }
}

class AndroidMixers(private val audio: AudioManager) : Mixers {
    private val platform = HashMap<Mixer, AudioMixerAttributes>()

    override val available: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    override fun outputs(): List<MixerDevice> = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { MixerDevice(it.id, it.type) }

    override fun routed(): List<MixerDevice> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return emptyList()
        return audio.getAudioDevicesForAttributes(MEDIA).map { MixerDevice(it.id, it.type) }
    }

    override fun supported(device: Int): List<Mixer> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return emptyList()
        val d = find(device) ?: return emptyList()
        val out = ArrayList<Mixer>()
        for (m in audio.getSupportedMixerAttributes(d)) {
            val mixer = m.mixer()
            platform[mixer] = m
            out.add(mixer)
        }
        return out
    }

    override fun set(device: Int, mixer: Mixer): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        val d = find(device) ?: return false
        val attributes = platform[mixer] ?: return false
        return try {
            audio.setPreferredMixerAttributes(MEDIA, d, attributes)
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    override fun get(device: Int): Mixer? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        val d = find(device) ?: return null
        return audio.getPreferredMixerAttributes(MEDIA, d)?.mixer()
    }

    override fun clear(device: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val d = find(device) ?: return
        audio.clearPreferredMixerAttributes(MEDIA, d)
    }

    private fun find(id: Int): AudioDeviceInfo? = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.id == id }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun AudioMixerAttributes.mixer(): Mixer = Mixer(mixerBehavior, format.encoding, format.sampleRate, format.channelMask, format.channelCount)

    companion object {
        val MEDIA: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
    }
}
