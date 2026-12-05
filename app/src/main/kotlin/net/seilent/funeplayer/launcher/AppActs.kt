package net.seilent.funeplayer.launcher

import android.graphics.Rect
import net.seilent.funekit.kit.MenuForm
import net.seilent.funekit.kit.motion.Overlay
import net.seilent.funekit.screens.music.overlay.INFO
import net.seilent.funekit.screens.settings.SettingSheet

class AppActs(
    private val apps: Apps,
    private val open: (SettingSheet, (Int) -> Boolean) -> Overlay?,
    private val log: (String) -> Unit = {},
) {
    private sealed interface Act {
        data object Info : Act
    }

    fun held(app: AppEntry, bounds: Rect?): Boolean {
        val rows = listOf<Pair<String, Act>>(INFO to Act.Info)
        val sheet = SettingSheet(MenuForm.Sheet, app.label, rows.map { it.first }, mixedTitle = true)
        return open(sheet) { i -> rows.getOrNull(i)?.let { act(app, bounds, it.second) } ?: true } != null
    }

    private fun act(app: AppEntry, bounds: Rect?, a: Act): Boolean {
        when (a) {
            Act.Info -> if (!apps.info(app, bounds)) log("app info: ${app.pkg} not opened")
        }
        return true
    }
}
