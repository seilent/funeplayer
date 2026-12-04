package net.seilent.funeplayer.settings

import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.api.Settings
import net.seilent.funekit.api.engine.Dac
import net.seilent.funekit.api.engine.Output
import net.seilent.funekit.api.engine.Outputs
import net.seilent.funekit.api.engine.Sound
import net.seilent.funekit.fake.FakeSet
import net.seilent.funekit.screens.settings.SettingPivot
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.ui.settings.ActSheet
import net.seilent.funeplayer.ui.settings.SettingKey
import net.seilent.funeplayer.ui.settings.SettingsInfo
import net.seilent.funeplayer.ui.settings.SettingsSource
import net.seilent.funeplayer.ui.settings.settingRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayerRowsTest {
    private val fake = frozenFake(FakeSet.Main)
    private val sheets = mutableListOf<ActSheet>()
    private val ctx get() = RuntimeEnvironment.getApplication()

    private fun rows(settings: Settings = fake.settings, sources: List<SettingsSource> = emptyList(), usb: (Sound) -> Unit = {}): PlayerRows {
        val acts = SettingsActs(
            run = { b -> runBlocking { b() } },
            library = { fake.library },
            info = { SettingsInfo(sound = settings.sound.value, outputs = settings.outputs.value, usbAsk = true, photoSources = sources) },
            open = { sheets += it; null },
            tree = {},
            grant = { _, _ -> },
            home = {},
            access = {},
            donate = {},
            settings = { settings },
            usb = usb,
            warned = { dopWarned(ctx, it) },
            warn = { markDopWarned(ctx, it) },
        )
        return PlayerRows(mutableStateOf(emptyList<SettingPivot>())) { acts }
    }

    @Test
    fun usbDirectWithBitPerfectNotOfferedReachesTheUsbAsks() {
        val asking = MutableStateFlow(Outputs(listOf(Output.System, Output.Usb), dac = "Demo DAC", asks = true))
        val st = object : Settings by fake.settings {
            override val outputs: StateFlow<Outputs> = asking
        }
        val tapped = mutableListOf<Sound>()
        val before = fake.settings.sound.value
        assertTrue(runBlocking { rows(st) { tapped += it }.set(SettingKey.Output.name, "usb direct") })
        assertEquals(listOf(before.copy(output = Output.Usb)), tapped)
        assertEquals("the asks hold the update", before, fake.settings.sound.value)
    }

    @Test
    fun dopOnADacNeverWarnedShowsTheWarning() {
        runBlocking {
            fake.attachDac(Dac(1, 2, "s"), dop = true)
            fake.settings.update(fake.settings.sound.value.copy(output = Output.Usb))
        }
        assertEquals("premise: dop is offered and off", false, fake.settings.outputs.value.dop)
        assertTrue(runBlocking { rows().set(SettingKey.DsdOutput.name, "dop") })
        assertEquals("dsd output", sheets.last().title)
        assertEquals(false, fake.settings.outputs.value.dop)
    }

    @Test
    fun aValueNotInItsKeysListSendsNothing() {
        runBlocking {
            fake.attachDac(Dac(1, 2, "s"), dop = true)
            fake.settings.update(fake.settings.sound.value.copy(output = Output.Usb))
            fake.settings.setDop(true)
        }
        assertEquals("premise: dop is on", true, fake.settings.outputs.value.dop)
        assertFalse("a word not in the list is refused", runBlocking { rows().set(SettingKey.DsdOutput.name, "loud") })
        assertEquals(true, fake.settings.outputs.value.dop)
        assertTrue(sheets.isEmpty())
    }

    @Test
    fun fiveSecondsSendsAFiveThousandMsCrossfade() {
        assertTrue(runBlocking { rows().set(SettingKey.XFade.name, "5 s") })
        assertEquals(FIVE_S, fake.settings.sound.value.crossfadeMs)
    }

    @Test
    fun theYouTubeRowOpensItsSourceSheet() {
        val row = settingRows(SettingsInfo(photo = true, photoSources = YOUTUBE_ROWS)).flatMap { it.rows }.first { it.key == SettingKey.PhotoYouTube.name }
        assertTrue("the youtube row opens its source sheet", rows(sources = YOUTUBE_ROWS).open(row))
        assertEquals("youtube", sheets.last().title)
    }

    private companion object {
        const val FIVE_S = 5000
        val YOUTUBE_ROWS = listOf(SettingsSource("fanarttv", "fanart.tv", true, false), SettingsSource("youtube", "youtube", true))
    }
}
