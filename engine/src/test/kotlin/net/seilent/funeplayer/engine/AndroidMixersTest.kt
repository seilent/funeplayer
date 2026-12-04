package net.seilent.funeplayer.engine

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.google.common.collect.ImmutableList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.AudioDeviceInfoBuilder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidMixersTest {
    @Test
    fun theRoutedDeviceIsTheOneAndroidRoutesMediaTo() {
        val audio = RuntimeEnvironment.getApplication().getSystemService(AudioManager::class.java)
        val usb = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_USB_DEVICE).build()
        val speaker = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER).build()
        val calls = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build()
        shadowOf(audio).setAudioDevicesForAttributes(calls, ImmutableList.of(speaker))
        val m = AndroidMixers(audio)
        assertTrue(m.available)
        assertEquals(emptyList<MixerDevice>(), m.routed())
        shadowOf(audio).setAudioDevicesForAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build(), ImmutableList.of(usb))
        assertEquals(listOf(MixerDevice(usb.id, AudioDeviceInfo.TYPE_USB_DEVICE)), m.routed())
    }
}
