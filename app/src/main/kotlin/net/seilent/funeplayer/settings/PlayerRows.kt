package net.seilent.funeplayer.settings

import androidx.compose.runtime.State
import net.seilent.funekit.screens.settings.SettingPivot
import net.seilent.funekit.screens.settings.SettingRow
import net.seilent.funekit.screens.settings.SettingsRows
import net.seilent.funeplayer.ui.settings.SettingKey
import net.seilent.funeplayer.ui.settings.actOf

private val OPENED = setOf(
    SettingKey.Correction, SettingKey.Eq, SettingKey.LastFm, SettingKey.ListenBrainz, SettingKey.Folders, SettingKey.About, SettingKey.Sleep,
    SettingKey.PhotoCommons, SettingKey.PhotoDeezer, SettingKey.PhotoFanartTv, SettingKey.PhotoYouTube,
)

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
}
