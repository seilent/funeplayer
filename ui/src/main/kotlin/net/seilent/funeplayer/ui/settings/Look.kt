package net.seilent.funeplayer.ui.settings

import net.seilent.funekit.kit.Accent
import net.seilent.funekit.screens.music.nowplaying.LyricsStyle
import net.seilent.funekit.screens.music.nowplaying.NoSynced
import net.seilent.funekit.screens.saver.KeepCharge
import net.seilent.funekit.screens.saver.SaverMode

private const val ON = "on"
private const val OFF = "off"
private const val BLACK = "black"
private const val GRAY = "gray"

enum class Clock(val word: String) {
    H24("24h"),
    H12("12h"),
    Off("off"),
}

data class Look(
    val accentHue: Int = Accent.defaultHue,
    val accentOff: Boolean = true,
    val clock: Clock = Clock.H24,
    val percent: Boolean = false,
    val volume: Boolean = false,
    val quickplay: Boolean = true,
    val lock: Boolean = false,
    val saver: SaverMode = SaverMode.On,
    val saverLyrics: Boolean = false,
    val saverBlur: Boolean = false,
    val keepCharge: KeepCharge = KeepCharge.Off,
    val keepPlaying: Boolean = false,
    val navBar: Boolean = true,
    val gestures: Boolean = false,
    val black: Boolean = true,
    val lyricsStyle: LyricsStyle = LyricsStyle.Text,
    val noSynced: NoSynced = NoSynced.Saver,
    val npWhenIdle: Boolean = true,
) {
    fun offered(o: Offered): Look = if (o.saver) this else copy(saver = SaverMode.Off, saverLyrics = false, saverBlur = false)

    companion object {
        const val ACCENT_OFF = "accentOff"
        const val ACCENT_HUE = "accentHue"
        const val CLOCK = "clock"
        const val BATTERY_PERCENT = "batteryPercent"
        const val STATUS_VOLUME = "statusVolume"
        const val QUICKPLAY = "quickplay"
        const val SCREEN_LOCK = "screenLock"
        const val SAVER_MODE = "saverMode"
        const val SAVER_LYRICS_SCENE = "saverLyricsScene"
        const val SAVER_BLUR = "saverBlur"
        const val ON_WHILE_CHARGING = "onWhileCharging"
        const val ON_WHILE_PLAYING = "onWhilePlaying"
        const val NAV_BAR = "navBar"
        const val GESTURES = "gestures"
        const val BACKGROUND = "background"
        const val LYRICS_STYLE = "lyricsStyle"
        const val NO_SYNCED = "noSyncedLyrics"
        const val NOW_PLAYING_WHEN_IDLE = "nowPlayingWhenIdle"
        val BACKGROUNDS = listOf(GRAY, BLACK)

        fun word(m: SaverMode): String = m.name.lowercase()

        fun word(c: KeepCharge): String = c.name.lowercase()

        fun word(s: LyricsStyle): String = s.name.lowercase()

        fun word(n: NoSynced): String = n.name.lowercase()

        fun of(values: Map<String, String>, saver: SaverMode = SaverMode.On): Look {
            val d = Look()
            return Look(
                accentHue = values[ACCENT_HUE]?.toIntOrNull()?.let(Accent::onGrid) ?: d.accentHue,
                accentOff = onOff(values[ACCENT_OFF]) ?: d.accentOff,
                clock = Clock.entries.firstOrNull { it.word == values[CLOCK] } ?: d.clock,
                percent = onOff(values[BATTERY_PERCENT]) ?: d.percent,
                volume = onOff(values[STATUS_VOLUME]) ?: d.volume,
                quickplay = onOff(values[QUICKPLAY]) ?: d.quickplay,
                lock = onOff(values[SCREEN_LOCK]) ?: d.lock,
                saver = SaverMode.entries.firstOrNull { word(it) == values[SAVER_MODE] } ?: saver,
                saverLyrics = onOff(values[SAVER_LYRICS_SCENE]) ?: d.saverLyrics,
                saverBlur = onOff(values[SAVER_BLUR]) ?: d.saverBlur,
                keepCharge = KeepCharge.entries.firstOrNull { word(it) == values[ON_WHILE_CHARGING] } ?: d.keepCharge,
                keepPlaying = onOff(values[ON_WHILE_PLAYING]) ?: d.keepPlaying,
                navBar = onOff(values[NAV_BAR]) ?: d.navBar,
                gestures = onOff(values[GESTURES]) ?: d.gestures,
                black = when (values[BACKGROUND]) {
                    BLACK -> true
                    GRAY -> false
                    else -> d.black
                },
                lyricsStyle = LyricsStyle.entries.firstOrNull { word(it) == values[LYRICS_STYLE] } ?: d.lyricsStyle,
                noSynced = NoSynced.entries.firstOrNull { word(it) == values[NO_SYNCED] } ?: d.noSynced,
                npWhenIdle = onOff(values[NOW_PLAYING_WHEN_IDLE]) ?: d.npWhenIdle,
            )
        }

        private fun onOff(word: String?): Boolean? = when (word) {
            ON -> true
            OFF -> false
            else -> null
        }
    }
}
