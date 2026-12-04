package net.seilent.funeplayer.launcher.ui

import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.kit.home.HomeGeo
import net.seilent.funekit.kit.home.HomeMenu
import net.seilent.funekit.scale
import net.seilent.funeplayer.launcher.AppEntry
import net.seilent.funeplayer.launcher.AppRow
import net.seilent.funeplayer.ui.settings.Clock
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

class HomeTest {
    private val none = Insets(0, 0, 0, 0)

    private fun geo(w: Int, h: Int, items: Int) = HomeGeo(scale(Window(w, h, 35, none, none, none, none, none), Nav.None, Surface.Home), items)

    @Test
    fun thePlaylistsSubtitleCountsTheListsAndReadsNowPlayingSavedWithNone() {
        assertEquals("3 playlists", homeSub("", 3)(HomeKey.Playlists))
        assertEquals("1 playlist", homeSub("", 1)(HomeKey.Playlists))
        assertEquals("now playing saved", homeSub("", 0)(HomeKey.Playlists))
        assertEquals("recent new", homeSub("", 3)(HomeKey.History))
    }

    @Test
    fun theMenuViewAndScrollLimitFollowTheDesignTable() {
        val v1 = geo(240, 320, 5)
        assertEquals(222.4f, v1.view, 0.01f)
        assertEquals(52.6f, v1.limit, 0.01f)
        assertEquals(107.6f, geo(240, 320, 6).limit, 0.01f)
        val r1 = geo(480, 800, 5)
        assertEquals(302.4f, r1.view, 0.01f)
        assertEquals(0f, r1.limit, 0f)
        assertEquals(27.6f, geo(480, 800, 6).limit, 0.01f)
        val a105 = geo(720, 1280, 5)
        assertEquals(329.07f, a105.view, 0.01f)
        assertEquals(0f, a105.limit, 0f)
        assertEquals(0f, geo(720, 1280, 6).limit, 0f)
    }

    @Test
    fun theWatermarkSitsAtItsBoardBaselineAtTheEndOfTheScroll() {
        val v1 = geo(240, 320, 5)
        assertEquals(304f + 52.6f, v1.watermarkBaseline, 0.01f)
        assertEquals(320 + 53, v1.contentPx)
        assertEquals(410.67f, geo(720, 1280, 5).watermarkBaseline, 0.01f)
    }

    @Test
    fun aTapScrollsAPartlyShownItemIntoView() {
        val v1 = geo(240, 320, 5)
        assertEquals(52.6f, v1.want(4, 0f), 0.01f)
        assertEquals(0f, v1.want(0, 52.6f), 0f)
        assertEquals(10f, v1.want(2, 10f), 0f)
    }

    @Test
    fun aFocusedItemThatLeavesTheViewMovesToTheNearestFullyShownOne() {
        val v1 = geo(240, 320, 5)
        val m = HomeMenu(5)
        m.afterScroll(52.6f, v1, 0)
        assertEquals(1, m.focus.row)
        val n = HomeMenu(5)
        n.move(4, 0, false)
        n.afterScroll(0f, v1, 0)
        assertEquals(3, n.focus.row)
    }

    @Test
    fun theAppsSubtitleListsAtMostThreeNamesLowerCaseCutToTheWidth() {
        val w: (String) -> Int = { it.length * 64 }
        assertEquals("snake tidal", appsSub(listOf("Snake", "TIDAL"), 64 * 100, w))
        assertEquals("maps notes camera", appsSub(listOf("Maps", "Notes", "Camera", "Clock"), 64 * 100, w))
        assertEquals("Ärzte", appsSub(listOf("ÄRZTE"), 64 * 100, w))
        assertEquals("snake", appsSub(listOf("Snake", "TIDAL"), 64 * 8, w))
        assertEquals("no apps", appsSub(emptyList(), 64 * 100, w))
    }

    @Test
    fun theAppsNamesAreNewestInstalledFirstOnePerLabelWithoutTheLauncherItself() {
        fun row(pkg: String, label: String, installed: Long, user: Long = 0) = AppRow(AppEntry(pkg, "$pkg.Main", user, label, 1, 100, installed), 0)
        val rows = listOf(
            row("a", "Alarm", 10), row("c", "Camera", 30), row("self", "funeplayer", 40), row("m", "Maps", 20), row("c", "Camera", 30, 10),
            row("n", "NOTES", 50), row("o", "Notes", 45), row("p", "MAPS", 5),
        )
        assertEquals(listOf("NOTES", "Camera", "Maps", "Alarm"), appsNames(rows, "self"))
    }

    @Test
    fun safeHomeAddsTheRetryItem() {
        assertEquals(listOf("music", "playlists", "history", "apps", "settings"), homeKeys(false).map { it.word })
        assertEquals(listOf("music", "playlists", "history", "apps", "settings", "retry"), homeKeys(true).map { it.word })
    }

    @Test
    fun theCoverHomeHoldsMusicPlaylistsAndHistoryOnly() {
        assertEquals(listOf("music", "playlists", "history"), homeKeys(false, cover = true).map { it.word })
        assertEquals(listOf("music", "playlists", "history"), homeKeys(true, cover = true).map { it.word })
        assertEquals(homeKeys(false), homeKeys(false, cover = false))
        assertEquals(homeKeys(true), homeKeys(true, cover = false))
    }

    @Test
    fun theClockIsTwentyFourHourWithNoClockBeforeTheMinimumYear() {
        val c = Calendar.getInstance().apply { set(2026, Calendar.NOVEMBER, 10, 9, 5, 0) }
        assertEquals("9:05", clockText(c.timeInMillis, Clock.H24))
        c.set(2026, Calendar.NOVEMBER, 10, 21, 40, 0)
        assertEquals("21:40", clockText(c.timeInMillis, Clock.H24))
        c.set(2024, Calendar.NOVEMBER, 10, 21, 40, 0)
        assertEquals("", clockText(c.timeInMillis, Clock.H24))
    }

    @Test
    fun twelveHourReadsTheHourOneToTwelveWithNoAmOrPmAndOffReadsNothing() {
        val c = Calendar.getInstance()
        fun at(h: Int, m: Int): Long = c.apply { set(2026, Calendar.NOVEMBER, 10, h, m, 0) }.timeInMillis
        assertEquals("12:05", clockText(at(0, 5), Clock.H12))
        assertEquals("1:40", clockText(at(13, 40), Clock.H12))
        assertEquals("12:00", clockText(at(12, 0), Clock.H12))
        assertEquals("12:59", clockText(at(12, 59), Clock.H12))
        assertEquals("9:05", clockText(at(9, 5), Clock.H12))
        assertEquals("", clockText(at(13, 40), Clock.Off))
        c.set(2024, Calendar.NOVEMBER, 10, 13, 40, 0)
        assertEquals("", clockText(c.timeInMillis, Clock.H12))
    }
}
