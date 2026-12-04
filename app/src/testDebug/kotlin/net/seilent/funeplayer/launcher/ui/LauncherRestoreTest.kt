package net.seilent.funeplayer.launcher.ui

import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.kit.motion.MoveEnds
import net.seilent.funekit.kit.motion.MoveForms
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.stack.PageKind
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.scale
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.Player
import net.seilent.funekit.api.PlayerState
import net.seilent.funekit.api.Row
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.npInline
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funekit.screens.host.MusicEntry
import net.seilent.funekit.screens.music.Anchor
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.PageModel
import net.seilent.funekit.screens.music.PageModels
import net.seilent.funekit.screens.music.PushFrom
import net.seilent.funekit.screens.music.hub.HUB_ARTISTS
import net.seilent.funekit.screens.music.lists.ListViewModel
import net.seilent.funekit.screens.music.pivots
import net.seilent.funekit.screens.music.queue.QueueModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class LauncherRestoreTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val window = Window(240, 320, 35, none, none, none, none, none)
    private val home = scale(window, Nav.None, Surface.Home)
    private val page = scale(window, Nav.None, Surface.Page)
    private lateinit var stack: PageStack<Screen>
    private val anchor = Anchor(Kind.Song, 7, 12.5f)
    private val fake = frozenFake(FakeSet.Demo)
    private val music = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)

    private val pages = listOf(
        MusicPage.Hub,
        MusicPage.ListView(Listing.PlaylistTracks(3)),
        MusicPage.ListView(Listing.Favorites),
        MusicPage.Search("ab"),
    )

    private fun models(): PageModels = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages

    private fun launcher(source: MusicSource? = null): StateRestorationTester {
        val tester = StateRestorationTester(rule)
        val apps = Apps(RuntimeEnvironment.getApplication(), Handler(Looper.getMainLooper()))
        npInline(rule.activity)
        tester.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(apps, { null }, home, page, 0, false, {}, music = source?.let { m -> suspend { m } }) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        return tester
    }

    private fun fill(): List<Screen> = rule.runOnIdle {
        val m = models()
        pages.map { p ->
            Screen.Music(MusicEntry(stack.entry(), p)).also {
                val model = m.enter(it.entry, p)
                if (p == MusicPage.Hub) model.pivot = PIVOT
                if (p == pages[1]) model.anchor = anchor
                stack.pages.add(it)
            }
        }
    }

    private fun held(entries: List<Screen>): List<PageModel> = rule.runOnIdle {
        val m = models()
        entries.map { requireNotNull(m[(it as Screen.Music).entry]) }
    }

    private fun play(): Int {
        runBlocking { fake.player.play(Listing.Songs, fake.library.view().generation, START, 0) }
        val st = fake.player.state.value
        assertTrue(st.index > 0)
        assertTrue(st.index < st.queueSize)
        return st.index
    }

    private fun queue(): Screen.Music = rule.runOnIdle {
        Screen.Music(MusicEntry(stack.entry(), MusicPage.Queue)).also {
            models().enter(it.entry, it.page)
            stack.pages.add(it)
            Snapshot.sendApplyNotifications()
        }
    }

    private fun queueOf(s: Screen.Music): QueueModel? = models()[s.entry] as? QueueModel

    private fun processRestore(tester: StateRestorationTester) {
        rule.runOnIdle {
            rule.activity.viewModelStore.clear()
            npInline(rule.activity)
        }
        tester.emulateSavedInstanceStateRestore()
    }

    @Test
    fun aQueueEntryRestoresWithItsFocusOnTheCurrentSlot() {
        val slot = play()
        val tester = launcher(music)
        val q = queue()
        val before = rule.runOnIdle { requireNotNull(queueOf(q)) }
        processRestore(tester)
        rule.waitUntil { queueOf(q)?.opened == true }
        rule.runOnIdle {
            assertEquals(listOf(q), stack.pages.toList())
            val m = requireNotNull(queueOf(q))
            assertNotSame(before, m)
            assertEquals(slot, m.index)
            assertEquals(slot, m.focus.row)
        }
    }

    @Test
    fun aQueueRestoredBeforeThePlayersFirstStateOpensOnTheCurrentSlotWhenThatStateArrives() {
        val slot = play()
        val held = MutableStateFlow(PlayerState())
        val late = object : Player by fake.player {
            override val state: StateFlow<PlayerState> = held
        }
        val tester = launcher(MusicSource(fake.library, late, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics))
        val q = queue()
        processRestore(tester)
        rule.waitUntil { queueOf(q)?.lists?.size == 1 }
        rule.waitForIdle()
        rule.runOnIdle {
            val m = requireNotNull(queueOf(q))
            assertFalse(m.opened)
            assertTrue(m.focus.row != slot)
            held.value = fake.player.state.value
            Snapshot.sendApplyNotifications()
        }
        rule.waitUntil { queueOf(q)?.opened == true }
        rule.runOnIdle {
            val m = requireNotNull(queueOf(q))
            assertEquals(slot, m.index)
            assertEquals(slot, m.focus.row)
        }
    }

    @Test
    fun aRelaunchKeepsTheStackAndTheModels() {
        val tester = launcher()
        val saved = fill()
        val before = held(saved)
        tester.emulateSavedInstanceStateRestore()
        rule.runOnIdle {
            assertEquals(saved, stack.pages.toList())
            assertEquals(pages.size.toLong(), stack.entries)
        }
        held(saved).zip(before).forEach { (a, b) -> assertSame(b, a) }
    }

    @Test
    fun aProcessRestoreRebuildsTheStackAndItsModelsFromTheSavedEntries() {
        launcher()
        val saved = fill()
        val before = held(saved)
        val bundle = rule.runOnIdle { with(StackSaver) { SaverScope { true }.save(StackKeep(savedStack(stack, models()))) } }
        val old = rule.runOnIdle { models() }
        rule.runOnIdle { rule.activity.viewModelStore.clear() }
        assertTrue(old.entries.isEmpty())
        val fresh = rule.runOnIdle { models() }
        val back = PageStack<Screen>(MoveForms(), { PageKind.Plain }) { MoveEnds() }
        restoreStack(back, requireNotNull(StackSaver.restore(requireNotNull(bundle))).restored, fresh) {}
        assertEquals(saved, back.pages.toList())
        assertEquals(pages.size.toLong(), back.entries)
        val after = saved.map { requireNotNull(fresh[(it as Screen.Music).entry]) }
        after.zip(before).forEach { (a, b) -> assertNotSame(b, a) }
        assertEquals(pages, after.map { it.page })
        assertEquals(PIVOT, after[0].pivot)
        assertEquals(anchor, after[1].anchor)
        assertNull(after[2].anchor)
    }

    @Test
    fun aStackSavedWithNoAnchorIndexRestoresItsPagesAndModelsWithTheIndexUnknown() {
        val head = Row(LIST, Kind.Playlist, "Mix", "", null, writable = true)
        val word = MusicPage.Hub.pivots[PIVOT]
        val old = listOf<Any>(
            2L,
            arrayListOf<Any>("music", arrayListOf<Any>(0L, arrayListOf("hub"), arrayListOf<Any>(), false, arrayListOf<Any>()), arrayListOf<Any>(PIVOT, arrayListOf<Any>()), arrayListOf<Any>()),
            arrayListOf<Any>(
                "music",
                arrayListOf<Any>(1L, arrayListOf<Any>("list", arrayListOf<Any>("playlisttracks", LIST)), arrayListOf<Any>(0L, PIVOT, word, ROW), false, arrayListOf<Any>(LIST, "Playlist", "Mix", "", arrayListOf("n"), -1, -1L, -1, arrayListOf<Any>(), -1, -1, true)),
                arrayListOf<Any>(0, arrayListOf<Any>("Song", 7L, 12.5f)),
                arrayListOf<Any>(),
            ),
        )
        launcher()
        rule.runOnIdle { rule.activity.viewModelStore.clear() }
        val fresh = rule.runOnIdle { models() }
        val back = PageStack<Screen>(MoveForms(), { PageKind.Plain }) { MoveEnds() }
        restoreStack(back, requireNotNull(StackSaver.restore(old)).restored, fresh) {}
        val view = Screen.Music(MusicEntry(1L, MusicPage.ListView(Listing.PlaylistTracks(LIST)), PushFrom(0L, PIVOT, word, ROW), false, head))
        assertEquals(listOf(Screen.Music(MusicEntry(0L, MusicPage.Hub)), view), back.pages.toList())
        assertEquals(2L, back.entries)
        assertEquals(PIVOT, requireNotNull(fresh[0L]).pivot)
        assertEquals(Anchor(Kind.Song, 7, 12.5f, -1), requireNotNull(fresh[1L]).anchor)
        assertEquals(head, (fresh[1L] as ListViewModel).head)
        val again = requireNotNull(with(StackSaver) { SaverScope { true }.save(StackKeep(savedStack(back, fresh))) }) as List<*>
        assertEquals("the saver writes the index beside the older fields", listOf("Song", 7L, 12.5f, -1), ((again[2] as List<*>)[2] as List<*>)[1])
    }

    @Test
    fun everyPageFormRoundTripsThroughTheSaver() {
        val forms = listOf(
            Screen.Drawer,
            Screen.Music(MusicEntry(0, MusicPage.Hub)),
            Screen.Music(MusicEntry(1, MusicPage.Album(5), PushFrom(0, 0, "albums"), tile = true)),
            Screen.Music(MusicEntry(2, MusicPage.AlbumCol(4))),
            Screen.Music(MusicEntry(3, MusicPage.Artist(9), PushFrom(2, -1, ""))),
            Screen.Music(MusicEntry(4, MusicPage.Queue)),
            Screen.Music(MusicEntry(5, MusicPage.Playlists)),
            Screen.Music(MusicEntry(6, MusicPage.History)),
            Screen.Music(MusicEntry(7, MusicPage.Search("夜に"))),
            Screen.Music(MusicEntry(8, MusicPage.NowPlaying)),
            Screen.Music(MusicEntry(9, MusicPage.ListView(Listing.Favorites))),
            Screen.Music(MusicEntry(10, MusicPage.ListView(Listing.PlaylistTracks(2)))),
            Screen.Music(MusicEntry(11, MusicPage.ListView(Listing.Search("ab", Kind.Album)))),
            Screen.Music(MusicEntry(12, MusicPage.ListView(Listing.Search("ab")))),
            Screen.Music(MusicEntry(13, MusicPage.ListView(Listing.FolderTracks(6)))),
        )
        val keep = StackKeep(SavedStack(14, forms.map { SavedPage(it, PIVOT, anchor) }))
        val saved = with(StackSaver) { SaverScope { true }.save(keep) }
        val back = requireNotNull(StackSaver.restore(requireNotNull(saved)))
        val s = requireNotNull(back.restored)
        assertEquals(14L, s.entries)
        assertEquals(forms, s.pages.map { it.screen })
        assertEquals(0, s.pages[0].pivot)
        assertNull(s.pages[0].anchor)
        assertEquals(List(forms.size - 1) { PIVOT }, s.pages.drop(1).map { it.pivot })
        assertEquals(List(forms.size - 1) { anchor }, s.pages.drop(1).map { it.anchor })
    }

    @Test
    fun aRestoreDropsEveryModelWhoseEntryIsNotInTheSavedStack() {
        val tester = launcher()
        val saved = fill()
        val before = held(saved)
        rule.runOnIdle { models().enter(STRAY, MusicPage.Artist(3)) }
        tester.emulateSavedInstanceStateRestore()
        rule.runOnIdle {
            assertEquals(saved, stack.pages.toList())
            assertEquals(saved.map { (it as Screen.Music).entry }.toSet(), models().entries)
            assertNull(models()[STRAY])
        }
        held(saved).zip(before).forEach { (a, b) -> assertSame(b, a) }
    }

    @Test
    fun aRestoreWithNoSavedStackDropsEveryModelAndAPushOfEntryZeroBuildsAFreshOne() {
        val m = PageModels()
        val old = m.enter(0, MusicPage.Artist(3))
        old.pivot = PIVOT
        val s = PageStack<Screen>(MoveForms(), { PageKind.Plain }, enter = { if (it is Screen.Music) m.enter(it.entry, it.page) }) { MoveEnds() }
        restoreStack(s, null, m) {}
        assertTrue(m.entries.isEmpty())
        assertEquals(0L, s.entries)
        s.push(Screen.Music(MusicEntry(s.entry(), MusicPage.Artist(3))), MoveKind.T3)
        s.frame(0)
        val fresh = requireNotNull(m[0])
        assertNotSame(old, fresh)
        assertEquals(0, fresh.pivot)
        val hub = m.enter(0, MusicPage.Hub)
        assertNotSame(fresh, hub)
        assertEquals(MusicPage.Hub, hub.page)
        assertSame(hub, m.enter(0, MusicPage.Hub))
    }

    @Test
    fun aRestoredEntryOfAnAlbumWithNoPicturePopsT4zAndCarriesItsAlbum() {
        val tester = launcher(music)
        val (aid, row) = runBlocking {
            val v = fake.library.view()
            val a = v.page(Listing.Artists, 0, v.page(Listing.Artists, 0, 0).total).rows.first { it.title == NO_PICTURE_ARTIST }
            val l = Listing.ArtistAlbums(a.id)
            a.id to v.page(l, 0, v.page(l, 0, 0).total).rows.first { it.title == NO_PICTURE_ALBUM }
        }
        assertNull("premise: the album has no picture", row.art)
        val album = rule.runOnIdle {
            val m = models()
            val hub = Screen.Music(MusicEntry(stack.entry(), MusicPage.Hub))
            val artist = Screen.Music(MusicEntry(stack.entry(), MusicPage.Artist(aid), PushFrom(hub.entry, HUB_ARTISTS, ARTISTS)))
            val e = Screen.Music(MusicEntry(stack.entry(), MusicPage.Album(row.id), PushFrom(artist.entry, 0, ALBUMS), false, row))
            for (sc in listOf(hub, artist, e)) {
                m.enter(sc.entry, sc.page)
                stack.pages.add(sc)
            }
            Snapshot.sendApplyNotifications()
            e
        }
        rule.waitForIdle()
        processRestore(tester)
        rule.waitForIdle()
        val top = stack.top as Screen.Music
        assertEquals(album.entry, top.entry)
        assertEquals(row, top.music.head)
        rule.mainClock.autoAdvance = false
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.mainClock.advanceTimeBy(TURN_START)
        assertEquals(MoveKind.T4z, stack.turn?.kind)
        assertEquals(true, stack.turn?.popping)
        assertEquals("the pop carries the album through albumOf", row.id, stack.turn?.album)
    }

    companion object {
        private const val PIVOT = 2
        private const val STRAY = 9L
        private const val LIST = 3L
        private const val ROW = 2
        private const val START = 5
        private const val TURN_START = 32L
        private const val ARTISTS = "artists"
        private const val ALBUMS = "albums"
        private const val NO_PICTURE_ARTIST = "Dorian"
        private const val NO_PICTURE_ALBUM = "Lineage"
    }
}
