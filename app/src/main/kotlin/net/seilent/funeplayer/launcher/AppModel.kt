package net.seilent.funeplayer.launcher

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.seilent.funekit.core.Section
import net.seilent.funekit.kit.home.HomeEntry

const val APP_NAME = "appName."
const val APP_ICON = "appIcon."
const val APP_HIDDEN = "appHidden."
const val APP_ON = "on"
const val PIN_TOP = "pinTop"
const val PIN_QUICKPLAY = "pinQuickplay"
const val HOME_TEXT = "homeText."
const val HOME_ENTRIES = "homeEntries"

val APP_KEYED = listOf(APP_NAME, APP_ICON, APP_HIDDEN, HOME_TEXT)
val APP_LISTS = listOf(PIN_TOP, HOME_ENTRIES, PIN_QUICKPLAY)

fun appKey(user: Long, pkg: String, cls: String): String = "$user.$pkg/$cls"

fun appMarks(values: Map<String, String>): Map<String, String> = values.filterKeys { k -> k in APP_LISTS || APP_KEYED.any { k.startsWith(it) } }

fun appList(value: String?): List<String> = value?.split(' ')?.filter { it.isNotEmpty() }?.distinct().orEmpty()

fun appText(l: List<String>): String? = l.joinToString(" ").ifEmpty { null }

fun appHomes(values: Map<String, String>): List<Pair<String, String>> = appList(values[HOME_ENTRIES]).mapNotNull { k -> values[HOME_TEXT + k]?.let { k to it } }

data class AppEntry(val pkg: String, val cls: String, val user: Long, val label: String, val version: Long, val updated: Long, val installed: Long = 0, val name: String = label, val icon: Long = 0) {
    val key: String get() = appKey(user, pkg, cls)
}

data class AppRow(val app: AppEntry, val letter: Int)

data class AppHome(val app: AppEntry, override val word: String) : HomeEntry {
    override val sub: String get() = app.name
}

data class AppList(val rows: List<AppRow>, val top: List<AppRow>, val hidden: List<AppEntry>, val home: List<AppHome>, val quickplay: List<AppEntry>)

class AppModel(private val query: (user: Long, pkg: String?) -> List<AppEntry>, private var marks: Map<String, String> = emptyMap()) {
    private var apps: List<AppEntry> = emptyList()
    private val state = MutableStateFlow(AppList(emptyList(), emptyList(), emptyList(), emptyList(), emptyList()))
    val list: StateFlow<AppList> = state.asStateFlow()

    fun shown(m: Map<String, String> = marks): List<AppEntry> = apps.map { shown(it, m) }

    fun load(users: List<Long>) {
        apps = users.flatMap { query(it, null) }
        publish()
    }

    fun refresh(user: Long, pkgs: Collection<String>): List<AppEntry> {
        val fresh = pkgs.flatMap { query(user, it) }
        apps = replace(apps, user, pkgs, fresh)
        publish()
        return fresh.map { shown(it, marks) }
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

    private fun shown(a: AppEntry, m: Map<String, String>): AppEntry {
        val name = m[APP_NAME + a.key]
        val icon = m[APP_ICON + a.key]?.toLongOrNull() ?: 0L
        return if (name == null && icon == 0L) a else a.copy(name = name ?: a.label, icon = icon)
    }

    private fun publish() {
        val (hidden, listed) = shown().partition { marks[APP_HIDDEN + it.key] == APP_ON }
        val rows = sorted(listed)
        val by = rows.associateBy { it.app.key }
        val home = appHomes(marks).mapNotNull { (k, t) -> by[k]?.let { AppHome(it.app, t) } }
        state.value = AppList(rows, appList(marks[PIN_TOP]).mapNotNull { by[it] }, sorted(hidden).map { it.app }, home, appList(marks[PIN_QUICKPLAY]).mapNotNull { by[it]?.app })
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
