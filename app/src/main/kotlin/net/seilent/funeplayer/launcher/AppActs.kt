package net.seilent.funeplayer.launcher

import android.graphics.Rect
import net.seilent.funekit.kit.MenuForm
import net.seilent.funekit.kit.motion.Overlay
import net.seilent.funekit.screens.host.NAME_MAX
import net.seilent.funekit.screens.host.TypedAsk
import net.seilent.funekit.screens.music.overlay.INFO
import net.seilent.funekit.screens.music.overlay.NAME_NOT_ALLOWED
import net.seilent.funekit.screens.settings.SettingSheet

private const val RENAME = "rename app"
private const val UNDO_RENAME = "undo rename"

private fun typedName(t: String): String = t.lines().joinToString(" ").trim()

class AppActs(
    private val apps: Apps,
    private val open: (SettingSheet, (Int) -> Boolean) -> Overlay?,
    private val typed: (TypedAsk) -> Boolean,
    private val log: (String) -> Unit = {},
) {
    private sealed interface Act {
        data object Rename : Act

        data object UndoRename : Act

        data object Info : Act
    }

    fun held(app: AppEntry, bounds: Rect?, renamed: (String) -> Unit): Boolean {
        val rows = listOfNotNull<Pair<String, Act>>(
            RENAME to Act.Rename,
            (UNDO_RENAME to Act.UndoRename).takeIf { app.name != app.label },
            INFO to Act.Info,
        )
        val sheet = SettingSheet(MenuForm.Sheet, app.name, rows.map { it.first }, mixedTitle = true)
        return open(sheet) { i -> rows.getOrNull(i)?.let { act(app, bounds, it.second, renamed) } ?: true } != null
    }

    private fun act(app: AppEntry, bounds: Rect?, a: Act, renamed: (String) -> Unit): Boolean = when (a) {
        Act.Rename -> {
            lateinit var ask: TypedAsk
            ask = TypedAsk(RENAME, app.name, true, "", "", 0, 1, NAME_MAX, { t -> NAME_NOT_ALLOWED.takeIf { typedName(t).isEmpty() } }, { t -> if (t != ask.shown) rename(app, typedName(t), renamed) })
            !typed(ask)
        }
        Act.UndoRename -> {
            rename(app, app.label, renamed)
            true
        }
        Act.Info -> {
            if (!apps.info(app, bounds)) log("app info: ${app.pkg} not opened")
            true
        }
    }

    private fun rename(app: AppEntry, name: String, renamed: (String) -> Unit) {
        if (name == app.name) return
        apps.rename(app, name)
        renamed(name)
    }
}
