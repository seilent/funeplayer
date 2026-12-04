package net.seilent.funeplayer.launcher

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.seilent.funekit.core.Section

data class AppEntry(val pkg: String, val cls: String, val user: Long, val label: String, val version: Long, val updated: Long, val installed: Long = 0)

data class AppRow(val app: AppEntry, val letter: Int)

class AppModel(private val query: (user: Long, pkg: String?) -> List<AppEntry>) {
    private val state = MutableStateFlow<List<AppRow>>(emptyList())
    val rows: StateFlow<List<AppRow>> = state.asStateFlow()

    fun load(users: List<Long>) {
        state.value = sorted(users.flatMap { query(it, null) })
    }

    fun refresh(user: Long, pkgs: Collection<String>): List<AppEntry> {
        val fresh = pkgs.flatMap { query(user, it) }
        state.value = replace(state.value, user, pkgs, fresh)
        return fresh
    }

    fun drop(user: Long, pkgs: Collection<String>) {
        state.value = replace(state.value, user, pkgs, emptyList())
    }

    companion object {
        private val ORDER = compareBy<AppEntry>({ it.user }, { it.pkg }, { it.cls })

        fun sorted(apps: List<AppEntry>): List<AppRow> = Section.sorted(apps.sortedWith(ORDER)) { it.label }.map { (a, k) -> AppRow(a, k.letter) }

        fun replace(rows: List<AppRow>, user: Long, pkgs: Collection<String>, fresh: List<AppEntry>): List<AppRow> {
            val gone = pkgs.toSet()
            return sorted(rows.map { it.app }.filterNot { it.user == user && it.pkg in gone } + fresh)
        }

        fun first(rows: List<AppRow>, letter: Int): Int = Section.first(rows.size, letter) { rows[it].letter }
    }
}
