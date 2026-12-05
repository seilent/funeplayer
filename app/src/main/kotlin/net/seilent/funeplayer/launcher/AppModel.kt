package net.seilent.funeplayer.launcher

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.seilent.funekit.core.Section

const val APP_NAME = "appName."

val APP_KEYED = listOf(APP_NAME)

fun appKey(user: Long, pkg: String, cls: String): String = "$user.$pkg/$cls"

fun appMarks(values: Map<String, String>): Map<String, String> = values.filterKeys { k -> APP_KEYED.any { k.startsWith(it) } }

data class AppEntry(val pkg: String, val cls: String, val user: Long, val label: String, val version: Long, val updated: Long, val installed: Long = 0, val name: String = label) {
    val key: String get() = appKey(user, pkg, cls)
}

data class AppRow(val app: AppEntry, val letter: Int)

class AppModel(private val query: (user: Long, pkg: String?) -> List<AppEntry>, private var marks: Map<String, String> = emptyMap()) {
    private var apps: List<AppEntry> = emptyList()
    private val state = MutableStateFlow<List<AppRow>>(emptyList())
    val rows: StateFlow<List<AppRow>> = state.asStateFlow()

    fun load(users: List<Long>) {
        apps = users.flatMap { query(it, null) }
        publish()
    }

    fun refresh(user: Long, pkgs: Collection<String>): List<AppEntry> {
        val fresh = pkgs.flatMap { query(user, it) }
        apps = replace(apps, user, pkgs, fresh)
        publish()
        return fresh.map(::shown)
    }

    fun drop(user: Long, pkgs: Collection<String>) {
        apps = replace(apps, user, pkgs, emptyList())
        publish()
    }

    fun mark(next: Map<String, String>) {
        if (next == marks) return
        marks = next
        publish()
    }

    private fun shown(a: AppEntry): AppEntry = marks[APP_NAME + a.key]?.let { a.copy(name = it) } ?: a

    private fun publish() {
        state.value = sorted(apps.map(::shown))
    }

    companion object {
        private val ORDER = compareBy<AppEntry>({ it.user }, { it.pkg }, { it.cls })

        fun sorted(apps: List<AppEntry>): List<AppRow> = Section.sorted(apps.sortedWith(ORDER)) { it.name }.map { (a, k) -> AppRow(a, k.letter) }

        fun replace(apps: List<AppEntry>, user: Long, pkgs: Collection<String>, fresh: List<AppEntry>): List<AppEntry> {
            val gone = pkgs.toSet()
            return apps.filterNot { it.user == user && it.pkg in gone } + fresh
        }

        fun first(rows: List<AppRow>, letter: Int): Int = Section.first(rows.size, letter) { rows[it].letter }
    }
}
