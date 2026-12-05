package net.seilent.funeplayer.settings

import androidx.compose.runtime.State
import net.seilent.funekit.screens.music.nowplaying.AdjustCol
import net.seilent.funekit.screens.settings.SettingAdjust
import net.seilent.funekit.screens.settings.SettingPivot
import net.seilent.funekit.screens.settings.SettingRow
import net.seilent.funekit.screens.settings.SettingsRows
import net.seilent.funeplayer.ui.settings.SettingKey
import net.seilent.funeplayer.ui.settings.actOf
import net.seilent.funeplayer.ui.settings.balanceText

private val OPENED = setOf(
    SettingKey.Correction, SettingKey.Eq, SettingKey.LastFm, SettingKey.ListenBrainz, SettingKey.Folders, SettingKey.About, SettingKey.Sleep,
    SettingKey.PhotoCommons, SettingKey.PhotoDeezer, SettingKey.PhotoFanartTv, SettingKey.PhotoYouTube,
)

private const val LEFT_DB = "left db"
private const val RIGHT_DB = "right db"

private fun halfDb(h: Int): String {
    val n = if (h < 0) -h else h
    return (if (h < 0) "-" else "") + (n / 2) + (if (n % 2 == 1) ".5" else ".0")
}

class PlayerRows(override val pivots: State<List<SettingPivot>>, private val acts: () -> SettingsActs?) : SettingsRows {
    override fun open(row: SettingRow): Boolean {
        val key = SettingKey.valueOf(row.key)
        if (acts()?.withheldOpen(key) == true) return true
        if (key !in OPENED) return false
        actOf(row)?.let { acts()?.act(it) }
        return true
    }

    override suspend fun set(key: String, value: String): Boolean = acts()?.set(SettingKey.valueOf(key), value) == true

    override fun hold(row: SettingRow): Boolean {
        if (SettingKey.valueOf(row.key) != SettingKey.Rescan) return false
        return acts()?.let { it.rebuildAsk(); true } ?: false
    }

    override fun action(key: String) {
        pivots.value.flatMap { it.rows }.firstOrNull { it.key == key }?.let(::actOf)?.let { acts()?.act(it) }
    }

    override fun adjust(row: SettingRow, level: Int): SettingAdjust? {
        if (SettingKey.valueOf(row.key) != SettingKey.Balance) return null
        val lim = row.max
        val cols = listOf(
            AdjustCol(halfDb(if (level > 0) -level else 0), LEFT_DB, level > 0, level >= 0 && level < lim),
            AdjustCol(halfDb(if (level < 0) level else 0), RIGHT_DB, level < 0, level <= 0 && level > -lim),
        )
        return SettingAdjust(cols, row.title.lowercase(), balanceText(level))
    }
}
