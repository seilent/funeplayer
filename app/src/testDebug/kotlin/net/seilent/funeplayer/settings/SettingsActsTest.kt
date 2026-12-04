package net.seilent.funeplayer.settings

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import net.seilent.funekit.kit.MenuForm
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.motion.Overlay
import net.seilent.funekit.api.Busy
import net.seilent.funekit.api.Disconnected
import net.seilent.funekit.api.Expired
import net.seilent.funekit.api.Library
import net.seilent.funekit.api.LibraryView
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.Lyrics
import net.seilent.funekit.api.Page
import net.seilent.funekit.api.PlayModes
import net.seilent.funekit.api.PlayPrefs
import net.seilent.funekit.api.PlayThrough
import net.seilent.funekit.api.Player
import net.seilent.funekit.api.PlayerCaps
import net.seilent.funekit.api.Refused
import net.seilent.funekit.api.ResumeMode
import net.seilent.funekit.api.ScanProgress
import net.seilent.funekit.api.ScrobbleService
import net.seilent.funekit.api.ScrobbleView
import net.seilent.funekit.api.Scrobbling
import net.seilent.funekit.api.Settings
import net.seilent.funekit.api.engine.Crossfeed
import net.seilent.funekit.api.engine.Dac
import net.seilent.funekit.api.engine.Output
import net.seilent.funekit.api.engine.Outputs
import net.seilent.funekit.api.engine.Root
import net.seilent.funekit.api.engine.Sound
import net.seilent.funekit.api.engine.Tube
import net.seilent.funeplayer.client.LyricFetch
import net.seilent.funeplayer.client.Photos
import net.seilent.funeplayer.client.Scans
import net.seilent.funeplayer.engine.CoreFile
import net.seilent.funeplayer.launcher.Prefs
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funekit.fake.SetFile
import net.seilent.funeplayer.madeUp
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funeplayer.ui.settings.ActSheet
import net.seilent.funeplayer.ui.settings.CardSpace
import net.seilent.funeplayer.ui.settings.Look
import net.seilent.funeplayer.ui.settings.MOVE_DOWN
import net.seilent.funeplayer.ui.settings.MOVE_UP
import net.seilent.funeplayer.ui.settings.SettingKey
import net.seilent.funeplayer.ui.settings.SettingsAct
import net.seilent.funeplayer.ui.settings.SettingsFolder
import net.seilent.funeplayer.ui.settings.SettingsInfo
import net.seilent.funeplayer.ui.settings.foldersSheet
import net.seilent.funeplayer.ui.settings.removeFoldersSheet
import net.seilent.funeplayer.ui.settings.settingRows
import net.seilent.funeplayer.useMadeUp
import net.seilent.funeplayer.wire.Answer
import net.seilent.funeplayer.wire.ArtRow
import net.seilent.funeplayer.wire.ArtUse
import net.seilent.funeplayer.wire.ArtView
import net.seilent.funeplayer.wire.Item
import net.seilent.funeplayer.wire.PhotoCredit
import net.seilent.funeplayer.wire.PhotoRef
import net.seilent.funeplayer.wire.PickWindow
import net.seilent.funeplayer.wire.Reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsActsTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val fake = frozenFake(FakeSet.Main)
    private val sheets = mutableListOf<ActSheet>()
    private val grants = mutableListOf<Pair<Uri, Boolean>>()

    private fun info() = SettingsInfo(folders(fake.library.roots.value))

    private fun acts() = SettingsActs(
        run = { b -> runBlocking { b() } },
        library = { fake.library },
        info = ::info,
        open = { sheets += it; null },
        tree = {},
        grant = { u, w -> grants += u to w },
        home = {},
        access = {},
        donate = {},
    )

    private val ctx get() = RuntimeEnvironment.getApplication()

    private val finishes = AtomicInteger(0)

    private val tokens = mutableListOf<String>()

    private val counted = object : Scrobbling by fake.scrobbling {
        override suspend fun lastFmFinish() {
            finishes.incrementAndGet()
            fake.scrobbling.lastFmFinish()
        }

        override suspend fun listenBrainzToken(token: String): Boolean {
            tokens += token
            return fake.scrobbling.listenBrainzToken(token)
        }
    }

    private val urls = mutableListOf<String>()

    private val logs = mutableListOf<String>()

    private var thrown: Exception? = null

    private fun fail() {
        thrown?.let { throw it }
    }

    private val failingLibrary = object : Library by fake.library {
        override suspend fun removeRoot(treeUri: String) {
            fail()
            fake.library.removeRoot(treeUri)
        }
    }

    private val failingSettings = object : Settings by fake.settings {
        override suspend fun update(sound: Sound) {
            fail()
            fake.settings.update(sound)
        }

        override suspend fun setDop(on: Boolean) {
            fail()
            fake.settings.setDop(on)
        }
    }

    private val failingScrobbling = object : Scrobbling by fake.scrobbling {
        override suspend fun enable(service: ScrobbleService, on: Boolean) {
            fail()
            fake.scrobbling.enable(service, on)
        }

        override suspend fun lastFmStart(): String? {
            fail()
            return fake.scrobbling.lastFmStart()
        }

        override suspend fun lastFmFinish() {
            fail()
            fake.scrobbling.lastFmFinish()
        }

        override suspend fun listenBrainzToken(token: String): Boolean {
            fail()
            return fake.scrobbling.listenBrainzToken(token)
        }

        override suspend fun signOut(service: ScrobbleService) {
            fail()
            fake.scrobbling.signOut(service)
        }
    }

    private val links = MutableStateFlow(LINK)

    private val scanState = MutableStateFlow(ScanProgress(false, 0, false, 0, ASKED, ASKED, true))

    private val asks = mutableListOf<String>()

    private val pushed = mutableListOf<Pair<Long, Long>>()

    private var during: () -> Unit = {}

    private var refusal: Refused? = null

    private val toasts = mutableListOf<Pair<String, String>>()

    private var shownFolders: List<SettingsFolder>? = null

    private val rootsNow = MutableStateFlow(fake.library.roots.value)

    private val scans = object : Scans {
        override val link: StateFlow<Long> = links

        override suspend fun rescan(): Long {
            fail()
            asks += "rescan"
            during()
            return NUMBER
        }

        override suspend fun rebuild(): Long {
            fail()
            asks += "rebuild"
            during()
            refusal?.let { throw it }
            return NUMBER
        }
    }

    private val scanLibrary = object : Library by fake.library {
        override val scan: StateFlow<ScanProgress> = scanState

        override val roots: StateFlow<List<Root>> = rootsNow
    }

    private fun scanActs() = SettingsActs(
        run = { b -> runBlocking { b() } },
        library = { scanLibrary },
        info = { SettingsInfo(shownFolders ?: folders(fake.library.roots.value)) },
        open = { sheets += it; null },
        tree = {},
        grant = { _, _ -> },
        home = {},
        access = {},
        donate = {},
        log = { logs += it },
        scans = { scans },
        rescanPage = { n, link -> pushed += n to link },
        toast = { a, b -> toasts += a to b },
    )

    private fun rowOf(key: SettingKey) = settingRows(info()).flatMap { it.rows }.first { it.key == key.name }

    private fun held(a: SettingsActs, key: SettingKey = SettingKey.Rescan): Boolean = PlayerRows(mutableStateOf(settingRows(info()))) { a }.hold(rowOf(key))

    private val failingLyrics = object : Lyrics by fake.lyrics {
        override suspend fun setFetch(on: Boolean) {
            fail()
            fake.lyrics.setFetch(on)
        }
    }

    private fun failing(settings: Settings = failingSettings) = SettingsActs(
        run = { b -> runBlocking { b() } },
        library = { failingLibrary },
        info = { SettingsInfo(sound = fake.settings.sound.value, outputs = fake.settings.outputs.value) },
        open = { sheets += it; null },
        tree = {},
        grant = { _, _ -> },
        home = {},
        access = {},
        donate = {},
        settings = { settings },
        scrobbling = { failingScrobbling },
        lyrics = { failingLyrics },
        warned = { true },
        browse = { true },
        clip = { "a token" },
        log = { logs += it },
        scans = { scans },
    )

    private var addFails: Exception? = null
    private var addMisses = 0
    private var waitFails: Exception? = null
    private var waits = 0

    private val adding = object : Library by fake.library {
        override fun view(): LibraryView {
            val v = fake.library.view()
            return object : LibraryView by v {
                override suspend fun page(listing: Listing, offset: Int, count: Int): Page {
                    if (listing == Listing.Queue) waits++
                    waitFails?.let { throw it }
                    return v.page(listing, offset, count)
                }
            }
        }

        override suspend fun addRoot(treeUri: String) {
            addFails?.let { throw it }
            if (addMisses > 0) {
                addMisses--
                throw Disconnected()
            }
            fake.library.addRoot(treeUri)
        }
    }

    private fun adder(grant: (Uri, Boolean) -> Unit = { u, w -> grants += u to w }, canWrite: (Uri) -> Boolean = { false }) = SettingsActs(
        run = { b -> runBlocking { b() } },
        library = { adding },
        info = ::info,
        open = { sheets += it; null },
        tree = {},
        grant = grant,
        canWrite = canWrite,
        home = {},
        access = {},
        donate = {},
        log = { logs += it },
    )

    private fun player(made: (String) -> Unit = {}, clip: String = "", current: String? = null) = SettingsActs(
        run = { b -> runBlocking { b() } },
        library = { fake.library },
        info = { SettingsInfo(sound = fake.settings.sound.value, outputs = fake.settings.outputs.value, madeUp = current) },
        open = { sheets += it; null },
        tree = {},
        grant = { _, _ -> },
        home = {},
        access = {},
        donate = {},
        settings = { fake.settings },
        scrobbling = { counted },
        lyrics = { fake.lyrics },
        warned = { dopWarned(ctx, it) },
        warn = { markDopWarned(ctx, it) },
        browse = {
            urls += it
            true
        },
        clip = { clip },
        madeUp = made,
    )

    private class FakePhotos(private val rows: List<PhotoCredit> = emptyList()) : Photos {
        val asked = mutableListOf<Boolean>()
        override val on: StateFlow<Boolean> = MutableStateFlow(true)
        override val revision: StateFlow<Long> = MutableStateFlow(0L)
        override val art: StateFlow<ArtView> = MutableStateFlow(ArtView())
        override val browsing: StateFlow<Item.BrowseState> = MutableStateFlow(Item.BrowseState(0, 0))

        override suspend fun ref(ask: Photos.Ask): PhotoRef? = null

        override suspend fun bytes(ref: PhotoRef, w: Int, h: Int): ByteArray? = null

        override suspend fun credits(): List<PhotoCredit> = rows

        override suspend fun setOn(on: Boolean) {
            asked += on
        }

        override suspend fun block(ref: PhotoRef, wrong: Boolean): String? = null

        override suspend fun unblock(row: ArtRow) {}

        override suspend fun lists() = Answer.ArtLists(emptyList(), emptyList())

        override suspend fun setSources(order: List<String>, on: List<String>) {}

        override suspend fun setKey(key: String) {}

        override suspend fun clear(source: String?): Int = 0

        override suspend fun usage() = Answer.ArtUsage(ArtUse(0, 0), emptyMap())

        override suspend fun pickFor(ask: Photos.Ask) = Answer.PickFor(emptyList(), emptyList())

        override suspend fun browse(name: String, mbid: String?, px: Int, query: String): Long = 0

        override suspend fun tiles(session: Long, from: Int) = Answer.Browse(emptyList(), emptyList(), true)

        override suspend fun tile(session: Long, n: Int): ByteArray? = null

        override suspend fun offer(session: Long, tile: Int, name: String) = Reply.Offers(0, emptyList())

        override suspend fun gallery(file: String, name: String) = Reply.Offers(0, emptyList())

        override suspend fun link(text: String, name: String) = Reply.Offers(0, emptyList())

        override suspend fun preview(offer: Long, n: Int): ByteArray? = null

        override suspend fun stop(id: Long) {}

        override suspend fun pick(offer: Long, n: Int, window: PickWindow?, name: String, mbid: String?, library: Boolean) {}

        override suspend fun undoPick(row: ArtRow) {}

        override suspend fun tryAgain(row: ArtRow) {}
    }

    private fun photoActs(photos: Photos, browse: (String) -> Boolean = { false }) = SettingsActs(
        run = { b -> runBlocking { b() } },
        library = { fake.library },
        info = ::info,
        open = { sheets += it; null },
        tree = {},
        grant = { _, _ -> },
        home = {},
        access = {},
        donate = {},
        photos = { photos },
        browse = browse,
        log = { logs += it },
    )

    @Test
    fun theArtistPhotoPicksSetTheSwitch() {
        val photos = FakePhotos()
        val a = photoActs(photos)
        a.act(SettingsAct.Pick(SettingKey.ArtistPhoto, 0))
        a.act(SettingsAct.Pick(SettingKey.ArtistPhoto, 1))
        assertTrue(a.set(SettingKey.ArtistPhoto, "off"))
        assertEquals(listOf(false, true, false), photos.asked)
    }

    @Test
    fun aSourceRowMovesAndSwitchesByWord() {
        val asked = mutableListOf<String>()
        val fetch = object : LyricFetch {
            override val online: StateFlow<Long> = MutableStateFlow(0L)

            override val sources: StateFlow<List<Pair<String, Boolean>>> = MutableStateFlow(emptyList())

            override suspend fun phoneLyrics(title: String, artist: String, durationMs: Long): Pair<String, String>? = null

            override suspend fun setSource(id: String, on: Boolean) {
                asked += "$id $on"
            }

            override suspend fun moveSource(id: String, by: Int) {
                asked += "$id $by"
            }
        }
        val two = SettingsInfo(folders(fake.library.roots.value), sources = listOf("lrclib" to true, "netease" to false))
        val a = SettingsActs(
            run = { b -> runBlocking { b() } },
            library = { fake.library },
            info = { two },
            open = { sheets += it; null },
            tree = {},
            grant = { _, _ -> },
            home = {},
            access = {},
            donate = {},
            fetch = { fetch },
        )
        assertTrue(a.set(SettingKey.LyricsSource2, "on"))
        assertTrue(a.set(SettingKey.LyricsSource2, MOVE_UP))
        assertTrue(a.set(SettingKey.LyricsSource1, "off"))
        assertTrue(a.set(SettingKey.LyricsSource1, MOVE_DOWN))
        assertFalse("the first row has no move up", a.set(SettingKey.LyricsSource1, MOVE_UP))
        assertEquals(listOf("netease true", "netease -1", "lrclib false", "lrclib 1"), asked)
    }

    @Test
    fun aHeldPhotoWithACrcAndANameOpensItsSheetAndOthersOpenNone() {
        val a = photoActs(FakePhotos())
        val card = PhotoRef("card r0 source 0123456789abcdef 700 1700000000 420 310", 9, "Utada Hikaru", "commons", "X", "", card = true)
        val fetched = PhotoRef("fetch name:utada hikaru 5", 0x5EC5, "Utada Hikaru", "commons", "Jane Doe", PAGE)
        assertTrue(a.held(card))
        assertTrue(a.held(fetched))
        assertFalse(a.held(card.copy(crc = 0)))
        assertFalse(a.held(card.copy(name = "  ")))
        assertFalse(a.held(null))
        assertEquals(listOf("Utada Hikaru", "Utada Hikaru"), sheets.map { it.title })
        assertEquals(listOf("commons, X", "art credits"), sheets[0].items)
        assertEquals(listOf("commons, Jane Doe", "block image", "art credits"), sheets[1].items)
        assertFalse(a.picked(sheets[0], 1))
        assertEquals("art credits", sheets.last().title)
        assertEquals(listOf("no credits"), sheets.last().items)
    }

    @Test
    fun theCreditsSheetListsEachCreditAndOpensOnlyHttpsPages() {
        val opened = mutableListOf<String>()
        val rows = listOf(
            PhotoCredit("aiko", "deezer", "Card Aiko", "", ""),
            PhotoCredit("Utada Hikaru", "commons", "Jane Doe", "CC BY 4.0", PAGE),
        )
        val a = photoActs(FakePhotos(rows)) { opened += it; false }
        a.act(SettingsAct.Credits)
        val sh = sheets.single()
        assertEquals(listOf("aiko", "Utada Hikaru"), sh.items)
        assertEquals(listOf("Card Aiko", "Jane Doe, CC BY 4.0"), sh.values)
        assertFalse(a.picked(sh, 0))
        assertTrue(opened.isEmpty())
        assertTrue(a.picked(sh, 1))
        assertEquals(listOf(PAGE), opened)
        assertTrue(logs.contains("art credits: no browser"))
        photoActs(FakePhotos()).act(SettingsAct.Credits)
        assertEquals(listOf("no credits"), sheets.last().items)
    }

    @Test
    fun aPickedTreeTakesItsGrantAndIsAdded() {
        val uri = Uri.parse(TREE)
        acts().added(uri)
        assertEquals(listOf(uri to false), grants)
        assertTrue(fake.library.roots.value.any { it.uri == TREE })
        val before = fake.library.roots.value
        acts().added(null)
        assertEquals(before, fake.library.roots.value)
    }

    @Test
    fun aFolderIsRemovedOnlyAfterItsConfirm() {
        val a = acts()
        val roots = fake.library.roots.value
        assertTrue("premise: the fixture has a folder", roots.isNotEmpty())
        a.act(SettingsAct.Folders)
        val sheet = sheets.single()
        assertEquals(MenuForm.Sheet, sheet.form)
        assertEquals(foldersSheet(info()).items, sheet.items)
        assertFalse("remove folder keeps the sheet to its folder pick", a.picked(sheet, sheet.items.indexOf("remove folder")))
        val pick = sheets.last()
        assertEquals("remove folder", pick.title)
        assertEquals(removeFoldersSheet(info()).items, pick.items)
        assertFalse("a pick that asks keeps the sheet to the confirm", a.picked(pick, 0))
        assertEquals(roots, fake.library.roots.value)
        val confirm = sheets.last()
        assertEquals(MenuForm.Dlg, confirm.form)
        assertEquals("remove folder?", confirm.title)
        assertTrue(a.picked(confirm, confirm.items.indexOf("keep")))
        assertEquals(roots, fake.library.roots.value)
        assertTrue(a.picked(confirm, confirm.items.indexOf("remove")))
        assertEquals(roots.drop(1), fake.library.roots.value)
    }

    @Test
    fun theHomeAndAccessValuesAreReadAgainAtEveryResume() {
        var reads = 0
        var home = false
        var shown: SettingsFacts? = null
        rule.setContent {
            shown = rememberSettingsFacts {
                reads++
                SettingsFacts(home, true, home)
            }
        }
        rule.waitForIdle()
        assertEquals(SettingsFacts(false, true, false), shown)
        home = true
        val at = reads
        rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
        assertTrue("read again at the resume", reads > at)
        assertEquals(SettingsFacts(true, true, true), shown)
    }

    @Test
    @Config(sdk = [27, 35])
    fun theLockscreenRowShowsFromApi29OnlyWhileFuneplayerIsHome() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).removeActivity(ComponentName(app, "${app.packageName}.Home"))
        lateinit var info: SettingsInfo
        rule.setContent { info = rememberSettingsInfo(null, null, null, false) }
        rule.waitForIdle()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            assertTrue(info.lockRow)
            return
        }
        assertFalse(info.lockRow)
        val roles = shadowOf(app.getSystemService(RoleManager::class.java))
        roles.addAvailableRole(RoleManager.ROLE_HOME)
        roles.addHeldRole(RoleManager.ROLE_HOME)
        rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
        assertTrue(info.lockRow)
    }

    @Test
    fun aCrossfeedPickUpdatesTheSoundTheSettingsHoldWhenThePickRuns() {
        val a = player()
        runBlocking { fake.settings.update(fake.settings.sound.value.copy(width = WIDTH)) }
        val stale = SettingsInfo(sound = fake.settings.sound.value.copy(width = OTHER))
        runBlocking { fake.settings.update(fake.settings.sound.value.copy(tube = Tube.Low)) }
        assertTrue("premise: the composed sound is a frame old", stale.sound != fake.settings.sound.value)
        val before = fake.settings.sound.value
        a.act(SettingsAct.Pick(SettingKey.Crossfeed, 2))
        assertEquals(before.copy(crossfeed = Crossfeed.ChuMoy), fake.settings.sound.value)
    }

    @Test
    fun aFirstDopPickOnADacWarnsAndItsTapSendsDsdThenLaterPicksSendAtOnce() {
        runBlocking {
            fake.attachDac(Dac(1, 2, "s"), dop = true)
            fake.settings.update(fake.settings.sound.value.copy(output = Output.Usb))
        }
        val dac = fake.settings.outputs.value.dac
        assertEquals("premise: dop is offered and off", false, fake.settings.outputs.value.dop)
        assertFalse("premise: never warned", dopWarned(ctx, dac ?: ""))
        val a = player()
        a.act(SettingsAct.Pick(SettingKey.DsdOutput, 0))
        assertEquals("dsd output", sheets.last().title)
        assertEquals(MenuForm.Dlg, sheets.last().form)
        assertEquals(false, fake.settings.outputs.value.dop)
        val warning = sheets.last()
        assertTrue(a.picked(warning, warning.items.size - 1))
        assertEquals(true, fake.settings.outputs.value.dop)
        assertTrue(dopWarned(ctx, dac ?: ""))
        a.act(SettingsAct.Pick(SettingKey.DsdOutput, 1))
        assertEquals(false, fake.settings.outputs.value.dop)
        val shown = sheets.size
        a.act(SettingsAct.Pick(SettingKey.DsdOutput, 0))
        assertEquals(shown, sheets.size)
        assertEquals(true, fake.settings.outputs.value.dop)
    }

    @Test
    fun aLastFmSignInOpensTheAuthPageAndTheNextResumeFinishesItOnce() {
        val a = player()
        a.act(SettingsAct.SignIn(ScrobbleService.LastFm))
        assertEquals(listOf("https://www.last.fm/api/auth/?api_key=fake&token=fake"), urls)
        assertEquals(0, finishes.get())
        a.resumed()
        assertEquals(1, finishes.get())
        assertEquals("fake", fake.scrobbling.view.value.lastFmUser)
        a.resumed()
        assertEquals(1, finishes.get())
    }

    @Test
    fun theComposedActsOpenTheAuthPageAsAViewAndFinishAtTheResume() {
        lateinit var a: SettingsActs
        val src = MusicSource(fake.library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics, fake.settings, fake.eq, counted)
        rule.setContent {
            val scope = rememberCoroutineScope()
            a = rememberSettingsActs(scope, src, SettingsInfo(), { null }, null)
        }
        rule.waitForIdle()
        rule.runOnIdle { a.act(SettingsAct.SignIn(ScrobbleService.LastFm)) }
        rule.waitForIdle()
        val i = shadowOf(rule.activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, i.action)
        assertEquals("https://www.last.fm/api/auth/?api_key=fake&token=fake", i.dataString)
        rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
        assertEquals(1, finishes.get())
        rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
        assertEquals(1, finishes.get())
    }

    @Test
    fun theInfoTakesTheScansNotReadCount() {
        val sched = TestCoroutineScheduler()
        val f = frozenFake(FakeSet.Main, sched)
        val src = MusicSource(f.library, f.player, f.quickplay, f.favorites, f.playlists, f.lyrics, f.settings)
        lateinit var info: SettingsInfo
        rule.setContent { info = rememberSettingsInfo(src, null, null, false) }
        rule.waitForIdle()
        f.notReadNextScan(3)
        runBlocking { f.library.rescan() }
        sched.advanceUntilIdle()
        rule.waitForIdle()
        assertEquals(3, info.notRead)
    }

    @Test
    fun theClipboardTokenSignsListenBrainzIn() {
        player(clip = "a token").act(SettingsAct.SignIn(ScrobbleService.ListenBrainz))
        assertEquals("fake", fake.scrobbling.view.value.listenBrainzUser)
    }

    @Test
    fun aLoggedPlayLeavesTheShownScrobbleViewUnchanged() {
        val v = ScrobbleView(lastFm = true, lastFmUser = "funefan", appKey = true)
        assertEquals(shownScrobble(v), shownScrobble(v.copy(queued = 3, signingIn = true)))
        assertNotEquals(shownScrobble(v), shownScrobble(v.copy(lastFmNote = "offline")))
    }

    @Test
    fun anEmptyOrBlankClipboardSendsNoListenBrainzToken() {
        player(clip = "").act(SettingsAct.SignIn(ScrobbleService.ListenBrainz))
        player(clip = "  ").act(SettingsAct.SignIn(ScrobbleService.ListenBrainz))
        assertEquals(emptyList<String>(), tokens)
        player(clip = "a token").act(SettingsAct.SignIn(ScrobbleService.ListenBrainz))
        assertEquals(listOf("a token"), tokens)
    }

    @Test
    fun aMadeUpLibraryPickOfTheCurrentValueRestartsNothing() {
        val calls = mutableListOf<String>()
        val a = player(made = { calls += it }, current = "huge")
        a.act(SettingsAct.Pick(SettingKey.MadeUp, 2))
        assertEquals(emptyList<String>(), calls)
        a.act(SettingsAct.Pick(SettingKey.MadeUp, 1))
        assertEquals(listOf("main"), calls)
    }

    @Test
    fun aMadeUpLibraryPickWritesTheCoreAndSetFilesAndTheRowReadsIt() {
        val dir = ctx.filesDir
        CoreFile.write(dir, CoreFile.JNI)
        val a = player(made = { useMadeUp(ctx, it) })
        assertEquals("off", madeUp(ctx))
        a.act(SettingsAct.Pick(SettingKey.MadeUp, 2))
        assertTrue(CoreFile.fake(dir))
        assertEquals(FakeSet.Huge, SetFile.read(dir))
        assertEquals("huge", settingRows(SettingsInfo(madeUp = madeUp(ctx))).flatMap { it.rows }.first { it.key == SettingKey.MadeUp.name }.value)
        a.act(SettingsAct.Pick(SettingKey.MadeUp, 0))
        assertFalse(CoreFile.fake(dir))
        assertEquals("off keeps the set", FakeSet.Huge, SetFile.read(dir))
        assertEquals("off", madeUp(ctx))
        a.act(SettingsAct.Pick(SettingKey.MadeUp, 1))
        assertEquals(FakeSet.Main, SetFile.read(dir))
        assertEquals("main", madeUp(ctx))
    }

    @Test
    fun aUsbDirectPickWhileTheDacAsksRunsTheAsksAndSendsNoUpdate() {
        val asking = MutableStateFlow(Outputs(listOf(Output.System, Output.Usb), dac = "Demo DAC", asks = true))
        val st = object : Settings by fake.settings {
            override val outputs: StateFlow<Outputs> = asking
        }
        val tapped = mutableListOf<Sound>()
        val a = SettingsActs(
            run = { b -> runBlocking { b() } },
            library = { fake.library },
            info = { SettingsInfo(sound = st.sound.value, outputs = asking.value, usbAsk = true) },
            open = { sheets += it; null },
            tree = {},
            grant = { _, _ -> },
            home = {},
            access = {},
            donate = {},
            settings = { st },
            usb = { tapped += it },
        )
        val before = fake.settings.sound.value
        a.act(SettingsAct.Pick(SettingKey.Output, 1))
        assertEquals(listOf(before.copy(output = Output.Usb)), tapped)
        assertEquals(before, fake.settings.sound.value)
        a.act(SettingsAct.UsbAsk)
        assertEquals(listOf(before.copy(output = Output.Usb), before), tapped)
        asking.value = asking.value.copy(asks = false)
        a.act(SettingsAct.UsbAsk)
        assertEquals("with no ask a tap on USB DAC does nothing", 2, tapped.size)
    }

    @Test
    fun everyActWhileThePlayerIsGoneLogsItsLine() {
        val a = failing()
        thrown = null
        a.act(SettingsAct.SignIn(ScrobbleService.LastFm))
        thrown = Disconnected()
        a.act(SettingsAct.RemoveFolder(fake.library.roots.value.first().uri))
        a.act(SettingsAct.Rescan)
        assertTrue(a.set(SettingKey.Output, "usb direct"))
        a.act(SettingsAct.SendDsd)
        a.act(SettingsAct.Pick(SettingKey.DsdOutput, 1))
        a.act(SettingsAct.Pick(SettingKey.DsdOutput, 0))
        a.act(SettingsAct.Pick(SettingKey.Crossfeed, 2))
        a.act(SettingsAct.SignOut(ScrobbleService.LastFm))
        a.act(SettingsAct.Pick(SettingKey.LyricsOnline, 1))
        a.act(SettingsAct.Pick(SettingKey.LastFm, 1))
        a.act(SettingsAct.SignIn(ScrobbleService.ListenBrainz))
        a.act(SettingsAct.SignIn(ScrobbleService.LastFm))
        a.resumed()
        val gone = listOf(
            "remove folder", "rescan", "output", "dsd output", "dsd output", "dsd output", "sound", "sign out", "lyrics online",
            "scrobbling", "sign in", "sign in", "sign in",
        ).map { "$it: player disconnected" }
        assertEquals(gone, logs)
    }

    private fun noScanActs() = SettingsActs(
        run = { b -> runBlocking { b() } },
        library = { scanLibrary },
        info = ::info,
        open = { sheets += it; null },
        tree = {},
        grant = { _, _ -> },
        home = {},
        access = {},
        donate = {},
        log = { logs += it },
        rescanPage = { n, link -> pushed += n to link },
    )

    @Test
    fun aRescanLibraryTapWithNoScansHandleLogsAndPushesNothing() {
        noScanActs().act(SettingsAct.Rescan)
        assertEquals(listOf("rescan: no player"), logs)
        assertEquals(emptyList<Pair<Long, Long>>(), pushed)
    }

    @Test
    fun aRescanLibraryTapWithNoOpenRequestAsksOneAndPushesThePageOnItsNumber() {
        scanActs().act(SettingsAct.Rescan)
        assertEquals(listOf("rescan"), asks)
        assertEquals(listOf(NUMBER to LINK), pushed)
        assertEquals(emptyList<String>(), logs)
    }

    @Test
    fun aRescanLibraryTapDuringAnOpenRequestTakesItsNumberAndAsksNothing() {
        scanState.value = ScanProgress(true, 3, false, 0, ASKED + 1, ASKED, true)
        scanActs().act(SettingsAct.Rescan)
        assertEquals(emptyList<String>(), asks)
        assertEquals(listOf(ASKED + 1 to LINK), pushed)
    }

    @Test
    fun aRescanWhileThePlayerIsGoneLogsAndPushesNothing() {
        thrown = Disconnected()
        scanActs().act(SettingsAct.Rescan)
        assertEquals(listOf("rescan: player disconnected"), logs)
        assertEquals(emptyList<Pair<Long, Long>>(), pushed)
    }

    @Test
    fun aRescanAnsweredAfterTheLinkMovedPushesNothing() {
        during = { links.value = LINK + 1 }
        scanActs().act(SettingsAct.Rescan)
        assertEquals(listOf("rescan"), asks)
        assertEquals(emptyList<Pair<Long, Long>>(), pushed)
        assertEquals(listOf("rescan: player changed"), logs)
    }

    @Test
    fun aHeldRescanLibraryOpensTheRebuildConfirmWithTheFocusOnCancel() {
        assertTrue(held(scanActs()))
        val c = sheets.single()
        assertEquals(MenuForm.Dlg, c.form)
        assertEquals("read every file again?", c.title)
        assertEquals(listOf("rebuild", "cancel"), c.items)
        assertEquals(1, c.focus)
        assertTrue(c.confirm)
        assertEquals(emptyList<String>(), asks)
    }

    @Test
    fun cancelAsksNothingAndRebuildAsksOneAndPushesThePage() {
        val a = scanActs()
        assertTrue(held(a))
        val c = sheets.single()
        a.picked(c, c.items.indexOf("cancel"))
        assertEquals(emptyList<String>(), asks)
        assertEquals(emptyList<Pair<Long, Long>>(), pushed)
        a.picked(c, c.items.indexOf("rebuild"))
        assertEquals(listOf("rebuild"), asks)
        assertEquals(listOf(NUMBER to LINK), pushed)
    }

    @Test
    fun aHoldWithAFolderNotPresentToastsItsNameAndOpensNothing() {
        shownFolders = listOf(SettingsFolder(TREE, "New", true), SettingsFolder(SECOND, "Second", false))
        assertTrue(held(scanActs()))
        assertEquals(listOf("folder not present" to "Second"), toasts)
        assertTrue("no confirm", sheets.isEmpty())
    }

    @Test
    fun aFolderGoneBetweenTheHoldAndThePickToastsAndAsksNothing() {
        val a = scanActs()
        assertTrue(held(a))
        val c = sheets.single()
        shownFolders = listOf(SettingsFolder(TREE, "New", false))
        a.picked(c, c.items.indexOf("rebuild"))
        assertEquals(listOf("folder not present" to "New"), toasts)
        assertEquals(emptyList<String>(), asks)
        assertEquals(emptyList<Pair<Long, Long>>(), pushed)
    }

    @Test
    fun aRefusedRebuildToastsTheFolderTheRootsReadOut() {
        val a = scanActs()
        refusal = Refused("folder not present")
        rootsNow.value = rootsNow.value.mapIndexed { i, r -> if (i == 0) r.copy(available = false) else r }
        a.act(SettingsAct.Rebuild)
        assertEquals(listOf("rebuild"), asks)
        assertEquals(listOf("folder not present" to folders(rootsNow.value).first().name), toasts)
        assertEquals(emptyList<Pair<Long, Long>>(), pushed)
    }

    @Test
    fun aHoldOnAnotherRowAnswersFalse() {
        assertFalse(held(scanActs(), SettingKey.Folders))
        assertTrue(sheets.isEmpty())
    }

    @Test
    fun aRebuildAnsweredAfterTheLinkMovedPushesNothing() {
        during = { links.value = LINK + 1 }
        scanActs().act(SettingsAct.Rebuild)
        assertEquals(listOf("rebuild"), asks)
        assertEquals(emptyList<Pair<Long, Long>>(), pushed)
        assertEquals(listOf("rebuild: player changed"), logs)
    }

    @Test
    fun aRebuildWhileThePlayerIsGoneLogsAndPushesNothing() {
        thrown = Disconnected()
        scanActs().act(SettingsAct.Rebuild)
        assertEquals(listOf("rebuild: player disconnected"), logs)
        assertEquals(emptyList<Pair<Long, Long>>(), pushed)
    }

    @Test
    fun aRebuildWithNoScansHandleLogsAndPushesNothing() {
        noScanActs().act(SettingsAct.Rebuild)
        assertEquals(listOf("rebuild: no player"), logs)
        assertEquals(emptyList<Pair<Long, Long>>(), pushed)
    }

    @Test
    fun aHoldWithNoActsAnswersFalse() {
        assertFalse(PlayerRows(mutableStateOf(settingRows(info()))) { null }.hold(rowOf(SettingKey.Rescan)))
    }

    @Test
    fun anActThatFailsOutsideItsSetFailsPlainly() {
        val a = failing()
        val broken = IllegalStateException("broken")
        thrown = broken
        assertSame(broken, assertThrows(IllegalStateException::class.java) { a.act(SettingsAct.Rescan) })
        val bad = IllegalArgumentException("bad")
        thrown = bad
        assertSame(bad, assertThrows(IllegalArgumentException::class.java) { a.act(SettingsAct.Pick(SettingKey.LyricsOnline, 1)) })
        thrown = broken
        assertSame(broken, assertThrows(IllegalStateException::class.java) { a.act(SettingsAct.Pick(SettingKey.Crossfeed, 2)) })
        assertEquals(emptyList<String>(), logs)
    }

    @Test
    fun anOutputPickNoLongerOfferedLogsAndKeepsTheOutput() {
        val a = failing(fake.settings)
        runBlocking { fake.detachDac() }
        assertTrue("premise: the fake offers no usb", Output.Usb !in fake.settings.outputs.value.offered)
        val before = fake.settings.sound.value.output
        assertTrue(a.set(SettingKey.Output, "usb direct"))
        assertEquals(listOf("output: output not offered"), logs)
        assertEquals(before, fake.settings.sound.value.output)
    }

    @Test
    fun aDsdPickNoLongerOfferedLogs() {
        assertEquals("premise: no dop dac", null, fake.settings.outputs.value.dop)
        failing(fake.settings).act(SettingsAct.Pick(SettingKey.DsdOutput, 1))
        assertEquals(listOf("dsd output: dop not offered"), logs)
    }

    @Test
    fun aSoundPickWithAStaleOutputLogs() {
        val stale = object : Settings by fake.settings {
            override suspend fun update(sound: Sound) {
                throw IllegalArgumentException("output not offered")
            }
        }
        failing(stale).act(SettingsAct.Pick(SettingKey.Crossfeed, 2))
        assertEquals(listOf("sound: output not offered"), logs)
    }

    @Test
    fun aStoppedFeatureLogsItsLine() {
        val a = failing()
        thrown = Refused("stopped")
        a.act(SettingsAct.Pick(SettingKey.LastFm, 1))
        a.act(SettingsAct.Pick(SettingKey.LyricsOnline, 1))
        assertEquals(listOf("scrobbling: stopped", "lyrics online: stopped"), logs)
    }

    @Test
    fun aFolderAddedAcrossARestartLands() {
        addMisses = 1
        adder().added(Uri.parse(TREE))
        assertEquals("one wait read", 1, waits)
        waitFails = Busy()
        addMisses = 1
        adder().added(Uri.parse(SECOND))
        assertEquals("the busy wait read", 2, waits)
        val roots = fake.library.roots.value.map { it.uri }
        assertTrue(roots.toString(), TREE in roots && SECOND in roots)
        assertEquals(listOf("add folder: $TREE grant read", "add folder: $SECOND grant read"), logs)
    }

    @Test
    fun aFolderAddWhoseWaitLosesThePlayerLogs() {
        addFails = Disconnected()
        waitFails = Disconnected()
        adder().added(Uri.parse(TREE))
        assertEquals(listOf("add folder: $TREE grant read", "add folder: player disconnected"), logs)
        assertTrue(fake.library.roots.value.none { it.uri == TREE })
    }

    @Test
    fun aFolderAddWhoseRootsCannotBeWrittenLogs() {
        addFails = Refused("roots not written: disk")
        adder().added(Uri.parse(TREE))
        assertEquals(listOf("add folder: $TREE grant read", "add folder: roots not written: disk"), logs)
        assertTrue(fake.library.roots.value.none { it.uri == TREE })
    }

    @Test
    fun aFolderAddTheHostRefusesFailsPlainly() {
        val refused = IllegalArgumentException("not a tree")
        addFails = refused
        assertSame(refused, assertThrows(IllegalArgumentException::class.java) { adder().added(Uri.parse(TREE)) })
        assertEquals(listOf("add folder: $TREE grant read"), logs)
    }

    @Test
    fun aFolderAddTakesTheWriteGrantOnlyWhenThePickerGaveOne() {
        val tree = Uri.parse(TREE)
        val second = Uri.parse(SECOND)
        adder(canWrite = { it == tree }).added(tree)
        adder(canWrite = { it == tree }).added(second)
        assertEquals(listOf(tree to true, second to false), grants)
        assertEquals(listOf("add folder: $TREE grant read write", "add folder: $SECOND grant read"), logs)
    }

    @Test
    fun aGrantThatFailsFailsPlainly() {
        val lost = SecurityException()
        assertSame(lost, assertThrows(SecurityException::class.java) { adder(grant = { _, _ -> throw lost }).added(Uri.parse(TREE)) })
        assertTrue(fake.library.roots.value.none { it.uri == TREE })
        assertTrue("a grant that fails logs no grant", logs.isEmpty())
    }

    @Test
    fun theSongCountReadLogsItsOutcomesAndKeepsTheRow() {
        val gen = MutableStateFlow(1L)
        val fails = mapOf(1L to Disconnected(), 2L to Busy(), 3L to Expired(3L))
        val counting = object : Library by fake.library {
            override val generation: StateFlow<Long> = gen

            override fun view(generation: Long): LibraryView {
                val v = fake.library.view()
                return object : LibraryView by v {
                    override suspend fun page(listing: Listing, offset: Int, count: Int): Page {
                        if (listing == Listing.Songs) fails[generation]?.let { throw it }
                        return v.page(listing, offset, count)
                    }
                }
            }
        }
        val src = MusicSource(counting, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
        lateinit var info: SettingsInfo
        rule.setContent { info = rememberSettingsInfo(src, null, null, false, log = { logs += it }) }
        rule.waitForIdle()
        gen.value = 2L
        rule.waitForIdle()
        gen.value = 3L
        rule.waitForIdle()
        assertEquals(listOf("songs: player disconnected", "songs: busy", "songs: generation 3 expired"), logs)
        assertEquals(-1, info.songs)
    }

    @Test
    fun theComposedActsLogThroughTheLauncherLog() {
        lateinit var a: SettingsActs
        thrown = Disconnected()
        val src = MusicSource(failingLibrary, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
        rule.setContent {
            val scope = rememberCoroutineScope()
            a = rememberSettingsActs(scope, src, SettingsInfo(), { null }, null, log = { logs += it }, scans = scans)
        }
        rule.waitForIdle()
        rule.runOnIdle { a.act(SettingsAct.Rescan) }
        rule.waitForIdle()
        assertEquals(listOf("rescan: player disconnected"), logs)
    }

    @Test
    fun theComposedActsFailPlainlyOutsideTheirSet() {
        lateinit var a: SettingsActs
        thrown = IllegalStateException("broken")
        val src = MusicSource(failingLibrary, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
        rule.setContent {
            val scope = rememberCoroutineScope()
            a = rememberSettingsActs(scope, src, SettingsInfo(), { null }, null, log = { logs += it }, scans = scans)
        }
        rule.waitForIdle()
        val x = assertThrows(IllegalStateException::class.java) {
            rule.runOnIdle { a.act(SettingsAct.Rescan) }
            rule.waitForIdle()
        }
        assertEquals("broken", x.message)
        assertEquals(emptyList<String>(), logs)
    }

    @Test
    fun eachLookPickSendsItsChangeAndAHuePickTurnsAccentOn() {
        val sent = mutableListOf<Map<String, String>>()
        val a = SettingsActs(
            run = { b -> runBlocking { b() } },
            library = { fake.library },
            info = ::info,
            open = { sheets += it; null },
            tree = {},
            grant = { _, _ -> },
            home = {},
            access = {},
            donate = {},
            look = { sent += it },
        )
        assertTrue(a.set(SettingKey.Accent, "off"))
        assertTrue(a.set(SettingKey.Accent, "120"))
        assertTrue(a.set(SettingKey.Clock, "12h"))
        assertTrue(a.set(SettingKey.Clock, "off"))
        assertTrue(a.set(SettingKey.BatteryPercent, "on"))
        assertTrue(a.set(SettingKey.StatusVolume, "on"))
        assertTrue(a.set(SettingKey.Quickplay, "off"))
        assertFalse("a word outside the row sends nothing", a.set(SettingKey.Clock, "7h"))
        assertEquals(
            listOf(
                mapOf("accentOff" to "on"),
                mapOf("accentHue" to "120", "accentOff" to "off"),
                mapOf("clock" to "12h"),
                mapOf("clock" to "off"),
                mapOf("batteryPercent" to "on"),
                mapOf("statusVolume" to "on"),
                mapOf("quickplay" to "off"),
            ),
            sent,
        )
        a.act(SettingsAct.Pick(SettingKey.Accent, 0))
        assertEquals("the off pick keeps the stored hue", mapOf("accentOff" to "on"), sent.last())
        assertTrue("no pick opens a sheet", sheets.isEmpty())
    }

    @Test
    fun aLockscreenPickWritesScreenLock() {
        val sent = mutableListOf<Map<String, String>>()
        val a = SettingsActs(
            run = { b -> runBlocking { b() } },
            library = { fake.library },
            info = ::info,
            open = { sheets += it; null },
            tree = {},
            grant = { _, _ -> },
            home = {},
            access = {},
            donate = {},
            look = { sent += it },
        )
        assertTrue(a.set(SettingKey.ScreenLock, "on"))
        assertTrue(a.set(SettingKey.ScreenLock, "off"))
        assertFalse(a.set(SettingKey.ScreenLock, "yes"))
        assertEquals(listOf(mapOf("screenLock" to "on"), mapOf("screenLock" to "off")), sent)
        assertTrue(sheets.isEmpty())
    }

    @Test
    fun aNavBarPickWritesThePrefs() {
        val prefs = Prefs.at(RuntimeEnvironment.getApplication())
        val a = SettingsActs(
            run = { b -> runBlocking { b() } },
            library = { fake.library },
            info = ::info,
            open = { sheets += it; null },
            tree = {},
            grant = { _, _ -> },
            home = {},
            access = {},
            donate = {},
            look = { prefs.write(it) },
        )
        assertTrue(a.set(SettingKey.NavBar, "off"))
        assertEquals("off", prefs.values.value[Look.NAV_BAR])
        assertFalse(Look.of(prefs.values.value).navBar)
        a.act(SettingsAct.Pick(SettingKey.NavBar, 1))
        assertEquals("on", prefs.values.value[Look.NAV_BAR])
        assertFalse(a.set(SettingKey.NavBar, "yes"))
        assertTrue(sheets.isEmpty())
    }

    @Test
    fun aGesturesPickWritesThePrefs() {
        val prefs = Prefs.at(RuntimeEnvironment.getApplication())
        val a = SettingsActs(
            run = { b -> runBlocking { b() } },
            library = { fake.library },
            info = ::info,
            open = { sheets += it; null },
            tree = {},
            grant = { _, _ -> },
            home = {},
            access = {},
            donate = {},
            look = { prefs.write(it) },
        )
        assertTrue(a.set(SettingKey.Gestures, "on"))
        assertEquals("on", prefs.values.value[Look.GESTURES])
        assertTrue(Look.of(prefs.values.value).gestures)
        a.act(SettingsAct.Pick(SettingKey.Gestures, 0))
        assertEquals("off", prefs.values.value[Look.GESTURES])
        assertTrue(sheets.isEmpty())
    }

    private val sleeps = mutableListOf<Int>()
    private val overlays = mutableListOf<Overlay>()
    private val reopened = mutableListOf<Triple<Overlay, ActSheet, (Int) -> Boolean>>()
    private var left = 0

    private val sleeper = object : Player by fake.player {
        override val caps = PlayerCaps(sleep = true)

        override suspend fun sleep(minutes: Int) {
            sleeps += minutes
        }
    }

    private fun sleepActs(reopens: Boolean = true) = SettingsActs(
        run = { b -> runBlocking { b() } },
        library = { fake.library },
        info = { SettingsInfo(folders(fake.library.roots.value), sleepLeft = left, sleep = true) },
        open = { sh ->
            sheets += sh
            Overlay(OverKind.Sheet).also { overlays += it }
        },
        tree = {},
        grant = { _, _ -> },
        home = {},
        access = {},
        donate = {},
        player = { sleeper },
        reopen = { o, sh, pick ->
            reopened += Triple(o, sh, pick)
            reopens
        },
    )

    @Test
    fun aSleepStepSendsItsMinutesAndOffWhileOffSendsNothing() {
        val a = sleepActs()
        a.act(SettingsAct.Value(SettingKey.Sleep))
        val sh = sheets.single()
        assertEquals("sleep timer", sh.title)
        assertTrue("a step closes the sheet", a.picked(sh, sh.items.indexOf("45 min")))
        assertEquals(listOf(45), sleeps)
        assertTrue(a.picked(sh, sh.items.indexOf("off")))
        assertEquals("off while off sends nothing", listOf(45), sleeps)
        left = 30
        a.act(SettingsAct.Value(SettingKey.Sleep))
        val running = sheets.last()
        assertTrue(a.picked(running, running.items.indexOf("off")))
        assertEquals("off while running cancels", listOf(45, 0), sleeps)
        assertTrue(a.picked(running, running.items.indexOf("120 min")))
        assertEquals("a step while running restarts it", listOf(45, 0, 120), sleeps)
    }

    @Test
    fun aMinuteDropReopensTheShownSleepSheetAndNothingElse() {
        val a = sleepActs()
        left = 45
        a.sleepChanged()
        assertTrue("with no sleep sheet shown nothing reopens", reopened.isEmpty())
        a.act(SettingsAct.Value(SettingKey.Sleep))
        left = 44
        a.sleepChanged()
        val (o, sh, pick) = reopened.single()
        assertSame("the sleep sheet's own overlay", overlays.last(), o)
        assertEquals(listOf("44 min left", "120 min", "90 min", "60 min", "45 min", "30 min", "15 min", "off"), sh.items)
        assertEquals("a focus moved to 90 min stays: the reopen leaves the focus to the menu", -1, sh.focus)
        assertEquals("and the mark", -1, sh.mark)
        assertTrue(pick(sh.items.indexOf("15 min")))
        assertEquals("the reopened sheet picks through its own items", listOf(15), sleeps)
        a.act(SettingsAct.Folders)
        left = 43
        a.sleepChanged()
        assertEquals("the folders sheet shown changes nothing", 1, reopened.size)
    }

    @Test
    fun theOpenAboutSheetShowsAMovedCardValueASecondLaterUntilItCloses() {
        val sched = TestCoroutineScheduler()
        val scope = TestScope(StandardTestDispatcher(sched))
        var space: CardSpace? = CardSpace(20480, 29696)
        var reads = 0
        val a = SettingsActs(
            run = { b -> scope.launch { b() } },
            library = { fake.library },
            info = ::info,
            open = { sh ->
                sheets += sh
                Overlay(OverKind.Sheet).also { overlays += it }
            },
            tree = {},
            grant = { _, _ -> },
            home = {},
            access = {},
            donate = {},
            reopen = { o, sh, pick ->
                reopened += Triple(o, sh, pick)
                true
            },
            card = {
                reads++
                space
            },
        )
        a.act(SettingsAct.About)
        sched.runCurrent()
        assertEquals("read before the open", 1, reads)
        assertEquals("21.5 gb free of 31.1 gb", sheets.single().values[2])
        space = CardSpace(19456, 29696)
        sched.advanceTimeBy(999)
        sched.runCurrent()
        assertTrue("nothing moves before the second", reopened.isEmpty())
        sched.advanceTimeBy(1)
        sched.runCurrent()
        val (o, sh, _) = reopened.single()
        assertSame(overlays.single(), o)
        assertEquals("20.4 gb free of 31.1 gb", sh.values[2])
        sched.advanceTimeBy(1000)
        sched.runCurrent()
        assertEquals("an unchanged value reopens nothing", 1, reopened.size)
        overlays.single().close(0L)
        val before = reads
        sched.advanceTimeBy(3000)
        sched.runCurrent()
        assertEquals("a closed sheet reads no more", before, reads)
        scope.cancel()
    }

    @Test
    fun aReopenThatFindsTheSheetGoneEndsTheLiveSheet() {
        val a = sleepActs(reopens = false)
        a.act(SettingsAct.Value(SettingKey.Sleep))
        left = 44
        a.sleepChanged()
        left = 43
        a.sleepChanged()
        assertEquals(1, reopened.size)
    }

    private val modeSets = mutableListOf<PlayPrefs>()
    private val modeFlow = MutableStateFlow(PlayPrefs())

    private val recorded = object : PlayModes {
        override val prefs: StateFlow<PlayPrefs> = modeFlow

        override suspend fun set(prefs: PlayPrefs) {
            modeSets += prefs
            modeFlow.value = prefs
        }
    }

    private val listFails = mutableListOf<Exception>()
    private var listPage = Int.MAX_VALUE

    private val lists = object : Library by fake.library {
        override fun view(): LibraryView {
            val v = fake.library.view()
            return object : LibraryView by v {
                override suspend fun page(listing: Listing, offset: Int, count: Int): Page {
                    if (listing == Listing.Playlists && listFails.isNotEmpty()) throw listFails.removeAt(0)
                    val p = v.page(listing, offset, count)
                    return if (listing == Listing.Playlists) p.copy(rows = p.rows.take(listPage)) else p
                }
            }
        }
    }

    private fun modeActs() = SettingsActs(
        run = { b -> runBlocking { b() } },
        library = { lists },
        info = { SettingsInfo(folders(fake.library.roots.value), modes = modeFlow.value) },
        open = { sh ->
            sheets += sh
            Overlay(OverKind.Sheet).also { overlays += it }
        },
        tree = {},
        grant = { _, _ -> },
        home = {},
        access = {},
        donate = {},
        reopen = { o, sh, pick ->
            reopened += Triple(o, sh, pick)
            true
        },
        modes = { recorded },
    )

    @Test
    fun aPlayThroughWordSetsItsModeAndPlaylistOpensTheListsWithNoSet() {
        val a = modeActs()
        assertTrue(a.set(SettingKey.PlayThrough, "folders"))
        assertEquals(listOf(PlayPrefs(PlayThrough.Folders)), modeSets)
        assertTrue(a.set(SettingKey.PlayThrough, "playlist"))
        assertEquals("playlist sends no set", 1, modeSets.size)
        assertEquals("the lists sheet opens loading", listOf("loading"), sheets.last().items)
        val lists = runBlocking { fake.library.view().page(Listing.Playlists, 0, LISTS).rows }
        assertTrue("premise: the fake has playlists", lists.isNotEmpty())
        val (o, sh, pick) = reopened.single()
        assertSame("the lists read reopens the loading sheet", overlays.last(), o)
        assertEquals(listOf("favorites") + lists.map { it.title }, sh.items)
        assertTrue(pick(1))
        assertEquals("a list pick sets playlist and the list", PlayPrefs(PlayThrough.Playlist, Listing.PlaylistTracks(lists[0].id)), modeSets.last())
        assertTrue(a.set(SettingKey.PlayThrough, "playlist"))
        val (_, again, favorites) = reopened.last()
        assertEquals("the current list is marked", 1, again.mark)
        assertTrue(favorites(0))
        assertEquals(PlayPrefs(PlayThrough.Playlist, Listing.Favorites), modeSets.last())
        assertTrue(a.set(SettingKey.PlayThrough, "albums"))
        assertEquals("a mode change keeps the list", PlayPrefs(PlayThrough.Albums, Listing.Favorites), modeSets.last())
    }

    @Test
    fun aDismissedListSheetLeavesThePrefs() {
        val a = modeActs()
        assertTrue(a.set(SettingKey.PlayThrough, "playlist"))
        assertTrue(modeSets.isEmpty())
        assertEquals(PlayPrefs(), modeFlow.value)
        left = 30
        a.sleepChanged()
        assertEquals("a minute drop leaves the lists sheet", 1, reopened.size)
    }

    @Test
    fun anExpiredListsReadIsReadAgainAndFillsTheSheet() {
        listFails += Expired(1)
        val a = modeActs()
        assertTrue(a.set(SettingKey.PlayThrough, "playlist"))
        val all = runBlocking { fake.library.view().page(Listing.Playlists, 0, LISTS).rows }
        assertEquals("the read after the expired one fills the sheet", listOf("favorites") + all.map { it.title }, reopened.single().second.items)
    }

    @Test
    fun aBusyListsReadIsReadAgainWhenTheLibraryMoves() {
        listFails += Busy("library loading")
        val a = modeActs()
        assertTrue(a.set(SettingKey.PlayThrough, "playlist"))
        assertTrue("a busy read leaves the loading sheet", reopened.isEmpty())
        a.libraryChanged()
        assertEquals("the library moving reads the lists again", 1, reopened.size)
        a.libraryChanged()
        assertEquals("a read that landed is not read again", 1, reopened.size)
    }

    @Test
    fun thePlaylistSheetReadsEveryPage() {
        listPage = 1
        val a = modeActs()
        assertTrue(a.set(SettingKey.PlayThrough, "playlist"))
        val all = runBlocking { fake.library.view().page(Listing.Playlists, 0, LISTS).rows }
        assertTrue("premise: the fake has two playlists or more", all.size >= 2)
        assertEquals(listOf("favorites") + all.map { it.title }, reopened.single().second.items)
    }

    @Test
    fun aResumePickSetsItsModeAndKeepsPlayThrough() {
        val a = modeActs()
        assertTrue(a.set(SettingKey.PlayThrough, "albums"))
        assertTrue(a.set(SettingKey.Resume, "track"))
        assertEquals(PlayPrefs(PlayThrough.Albums, null, ResumeMode.Track), modeSets.last())
        assertTrue(a.set(SettingKey.Resume, "off"))
        assertEquals(PlayPrefs(PlayThrough.Albums, null, ResumeMode.Off), modeSets.last())
        assertEquals("each pick sends one set", 3, modeSets.size)
        assertTrue("a resume pick opens no sheet", sheets.isEmpty())
    }

    private companion object {
        const val WIDTH = 50
        const val OTHER = 150
        const val TREE = "content://com.android.externalstorage.documents/tree/primary%3ANew"
        const val SECOND = "content://com.android.externalstorage.documents/tree/primary%3ASecond"
        const val PAGE = "https://commons.wikimedia.org/wiki/File:Hikaru_Utada.jpg"
        const val LISTS = 100
        const val LINK = 7L
        const val ASKED = 4L
        const val NUMBER = 5L
    }
}
