package net.seilent.funeplayer.launcher

import net.seilent.funekit.core.Section
import org.junit.Assert.assertEquals
import org.junit.Test

class AppModelTest {
    private val installed = HashMap<Pair<Long, String>, List<AppEntry>>()
    private val model = AppModel { user, pkg -> installed.filterKeys { it.first == user && (pkg == null || it.second == pkg) }.values.flatten() }

    private fun app(pkg: String, label: String, user: Long = 0, version: Long = 1, cls: String = "$pkg.Main") = AppEntry(pkg, cls, user, label, version, 100)

    private fun put(vararg apps: AppEntry) {
        apps.groupBy { it.user to it.pkg }.forEach { (k, v) -> installed[k] = v }
    }

    private fun labels() = model.rows.value.map { it.app.label }

    @Test
    fun loadSortsEveryProfileIntoSections() {
        put(app("b", "Zoo"), app("a", "Alpha"), app("c", "ヨアソビ"), app("d", "99 Red"), app("w", "Work Mail", user = 10))
        model.load(listOf(0, 10))
        assertEquals(listOf("99 Red", "Alpha", "Work Mail", "Zoo", "ヨアソビ"), labels())
        assertEquals(listOf("#", "a", "w", "z", "や"), model.rows.value.map { Section.letter(it.letter) })
    }

    @Test
    fun addedPackageJoinsInOrder() {
        put(app("a", "Alpha"), app("z", "Zoo"))
        model.load(listOf(0))
        put(app("m", "Mid"))
        val fresh = model.refresh(0, listOf("m"))
        assertEquals(listOf(app("m", "Mid")), fresh)
        assertEquals(listOf("Alpha", "Mid", "Zoo"), labels())
    }

    @Test
    fun removedPackageLeavesOtherProfiles() {
        put(app("a", "Alpha"), app("a", "Alpha", user = 10), app("z", "Zoo"))
        model.load(listOf(0, 10))
        installed.remove(0L to "a")
        model.drop(0, listOf("a"))
        assertEquals(listOf(app("a", "Alpha", user = 10), app("z", "Zoo")), model.rows.value.map { it.app })
    }

    @Test
    fun changedPackageReplacesItsActivities() {
        put(app("a", "Alpha"), app("z", "Zoo"))
        model.load(listOf(0))
        put(app("a", "Beta", version = 2), app("a", "Gamma", version = 2, cls = "a.Second"))
        val fresh = model.refresh(0, listOf("a"))
        assertEquals(2, fresh.size)
        assertEquals(listOf("Beta", "Gamma", "Zoo"), labels())
        assertEquals(listOf(2L, 2L, 1L), model.rows.value.map { it.app.version })
    }

    @Test
    fun unavailableThenAvailable() {
        put(app("a", "Alpha"), app("b", "Beta"), app("z", "Zoo"))
        model.load(listOf(0))
        model.drop(0, listOf("a", "b"))
        assertEquals(listOf("Zoo"), labels())
        model.refresh(0, listOf("a", "b"))
        assertEquals(listOf("Alpha", "Beta", "Zoo"), labels())
    }

    @Test
    fun refreshOfAGonePackageDropsIt() {
        put(app("a", "Alpha"), app("z", "Zoo"))
        model.load(listOf(0))
        installed.remove(0L to "a")
        assertEquals(emptyList<AppEntry>(), model.refresh(0, listOf("a")))
        assertEquals(listOf("Zoo"), labels())
    }

    @Test
    fun equalLabelsTieOnUserThenPackageThenClass() {
        val apps = listOf(
            app("b", "Same", user = 10), app("b", "Same", cls = "b.Z"), app("b", "Same", cls = "b.A"), app("a", "Same"),
        )
        val want = listOf(app("a", "Same"), app("b", "Same", cls = "b.A"), app("b", "Same", cls = "b.Z"), app("b", "Same", user = 10))
        assertEquals(want, AppModel.sorted(apps).map { it.app })
        assertEquals(want, AppModel.sorted(apps.reversed()).map { it.app })
    }

    @Test
    fun firstLandsOnTheNearestPresentLetter() {
        val rows = AppModel.sorted(listOf(app("d", "99 Red"), app("a", "Alpha"), app("b", "Arc"), app("w", "Work"), app("z", "Zoo")))
        assertEquals(listOf(0, 1, 1, 23, 26), rows.map { it.letter })
        assertEquals(0, AppModel.first(rows, 0))
        assertEquals(1, AppModel.first(rows, 1))
        assertEquals(1, AppModel.first(rows, 2))
        assertEquals(1, AppModel.first(rows, 11))
        assertEquals(3, AppModel.first(rows, 12))
        assertEquals(3, AppModel.first(rows, 13))
        assertEquals(4, AppModel.first(rows, 25))
        assertEquals(4, AppModel.first(rows, 37))
        assertEquals(0, AppModel.first(emptyList(), 5))
    }
}
