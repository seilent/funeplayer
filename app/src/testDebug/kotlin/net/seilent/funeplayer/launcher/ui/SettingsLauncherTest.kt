package net.seilent.funeplayer.launcher.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Roles
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Accent
import net.seilent.funekit.kit.Chrome
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.Menu
import net.seilent.funekit.kit.Toast
import net.seilent.funekit.kit.bandGround
import net.seilent.funekit.kit.groundBands
import net.seilent.funekit.kit.home.HomeGeo
import net.seilent.funekit.kit.hostGround
import net.seilent.funekit.kit.menuInk
import net.seilent.funekit.kit.motion.MoveEnds
import net.seilent.funekit.kit.motion.MoveForms
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.motion.Overlay
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.rolePx
import net.seilent.funekit.kit.stack.MovePaint
import net.seilent.funekit.kit.stack.PageKind
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.api.Library
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.engine.Dac
import net.seilent.funekit.api.engine.Output
import net.seilent.funekit.api.engine.Root
import net.seilent.funekit.fake.Fake
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.client.Scans
import net.seilent.funeplayer.engine.CoreFile
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.launcher.Apps
import net.seilent.funeplayer.launcher.Prefs
import net.seilent.funekit.screens.host.pageModels
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.PageModels
import net.seilent.funekit.screens.music.hub.songsLabel
import net.seilent.funekit.screens.settings.SETTINGS
import net.seilent.funekit.screens.settings.SettingsDraw
import net.seilent.funekit.screens.settings.SettingsId
import net.seilent.funekit.screens.settings.SettingsModel
import net.seilent.funekit.screens.settings.settingsDraw
import net.seilent.funeplayer.ui.pageModel
import net.seilent.funeplayer.ui.settings.DISPLAY
import net.seilent.funeplayer.ui.settings.LIBRARY
import net.seilent.funeplayer.ui.settings.MADE_OFF
import net.seilent.funeplayer.ui.settings.OUTPUT
import net.seilent.funeplayer.ui.settings.SYSTEM
import net.seilent.funeplayer.ui.settings.SettingKey
import net.seilent.funeplayer.ui.settings.SettingsFolder
import net.seilent.funeplayer.ui.settings.SettingsInfo
import net.seilent.funeplayer.ui.settings.settingRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class SettingsLauncherTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val window = Window(A105_W, A105_H, SDK, none, none, none, none, none)
    private val home = scale(window, Nav.None, Surface.Home)
    private val page = scale(window, Nav.None, Surface.Page)
    private val info = SettingsInfo(
        listOf(SettingsFolder("content://a/tree/primary%3AMusic", "Music", true)), false, SONGS, "0.1.0",
        homeHeld = true, homeOffered = true, access = false, madeUp = MADE_OFF,
    )
    private val apps by lazy { Apps(RuntimeEnvironment.getApplication(), Handler(Looper.getMainLooper())) }

    private fun launcherModels(): PageModels = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages

    private fun settingsModel(): SettingsModel = rule.runOnIdle { launcherModels().entries.firstNotNullOf { launcherModels()[it] as? SettingsModel } }

    private fun apply() = rule.runOnUiThread { Snapshot.sendApplyNotifications() }

    private fun settle() {
        apply()
        rule.mainClock.advanceTimeBy(SETTLE)
        apply()
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
    }

    private fun framesUntil(done: () -> Boolean): Boolean {
        var frames = 0
        while (!done()) {
            if (++frames > MAX_FRAMES) return false
            apply()
            rule.mainClock.advanceTimeByFrame()
            rule.waitForIdle()
        }
        return true
    }

    private fun tapSettingsItem(s: Scale) {
        val keys = homeKeys(false)
        val item = keys.indexOf(HomeKey.Settings)
        val em = rolePx(Roles.homeItem, s, s.stdPpu)
        val x = px(Tok.homeTextX, s.stdPpu) + em / 2f
        val y = Math.round(HomeGeo(s, keys.size).baseline(item) * s.stdPpu) - em / 3f
        rule.onRoot().performTouchInput {
            down(Offset(x, y))
            up()
        }
    }

    private fun tapRow(m: SettingsModel, s: Scale, key: SettingKey) {
        val r = m.rows(m.pivot).indexOfFirst { it.key == key.name }
        assertTrue("premise: the $key row is on the pivot", r >= 0)
        val y = px(s.board.page_contentTop, s.ppu) + m.tops(m.pivot)[r] + m.heights(m.pivot)[r] / 2
        rule.onRoot().performTouchInput {
            down(Offset(TAP_X, y.toFloat()))
            up()
        }
    }

    @Test
    fun theHomeSettingsItemOpensSettingsWithT2AndBackClosesItWithT4h() {
        lateinit var stack: PageStack<Screen>
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(apps, { null }, home, page, 0, false, {}) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        tapSettingsItem(home)
        settle()
        assertEquals(MoveKind.T2, stack.move.kind)
        assertEquals(Phase.Rest, stack.phase)
        val top = stack.top
        assertTrue("the top is the settings entry: $top", top is Screen.Settings)
        assertTrue(launcherModels()[(top as Screen.Settings).entry] is SettingsModel)
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        assertEquals(MoveKind.T4h, stack.move.kind)
        assertTrue(stack.pages.isEmpty())
        assertTrue(launcherModels().entries.isEmpty())
    }

    private fun drawFor(m: SettingsModel): SettingsDraw {
        var d: SettingsDraw? = null
        rule.setContent {
            val measurer = rememberTextMeasurer()
            val fonts = LocalFontFamilyResolver.current
            val density = LocalDensity.current
            d = settingsDraw(m, page, measurer, fonts, density, null, Ink.white, true)
        }
        rule.waitForIdle()
        return requireNotNull(d)
    }

    @Test
    fun theSpotsAndPivotSurviveAProcessRestoreAndRetainKeepsTheModel() {
        val models = pageModels { e, p -> pageModel(e, p) }
        val m = models.enter(ENTRY, SettingsId(SETTINGS)) as SettingsModel
        m.pivots = settingRows(info)
        val sys = m.names.indexOf(SYSTEM)
        drawFor(m)
        m.heightOf = { TALL }
        m.switchTo(sys, 0L)
        m.down(2, 0L)
        m.cancel(0L)
        m.afterScroll(SPOT_PX, 0L)
        val stack = PageStack<Screen>(MoveForms(), { PageKind.Plain }) { MoveEnds() }
        stack.pages.add(Screen.Settings(ENTRY))
        stack.entries = ENTRY + 1
        val kept = savedStack(stack, models)
        restoreStack(PageStack<Screen>(MoveForms(), { PageKind.Plain }) { MoveEnds() }, kept, models) {}
        assertSame(m, models[ENTRY])
        val bundle = with(StackSaver) { SaverScope { true }.save(StackKeep(kept)) }
        val fresh = pageModels { e, p -> pageModel(e, p) }
        val back = PageStack<Screen>(MoveForms(), { PageKind.Plain }) { MoveEnds() }
        restoreStack(back, requireNotNull(StackSaver.restore(requireNotNull(bundle))).restored, fresh) {}
        assertEquals(listOf<Screen>(Screen.Settings(ENTRY)), back.pages.toList())
        val r = fresh[ENTRY] as SettingsModel
        r.pivots = settingRows(info)
        r.heightOf = { TALL }
        r.view = m.view
        r.scale(page.ppu)
        assertEquals(sys, r.pivot)
        assertEquals(2, r.focusRow(sys))
        assertEquals(SPOT_PX, r.pane(sys).px)
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun theMadeUpLibraryRowOpensItsSheetInTheDebugBuildAndAWarmHomeClosesSettings() {
        val dir = rule.activity.filesDir
        CoreFile.write(dir, CoreFile.JNI)
        var homes by mutableIntStateOf(0)
        lateinit var stack: PageStack<Screen>
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(apps, { null }, home, page, homes, false, {}) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        tapSettingsItem(home)
        settle()
        val m = settingsModel()
        repeat(m.names.indexOf(SYSTEM) - m.pivot) {
            rule.onRoot().performTouchInput { swipeLeft(A105_W * FROM, A105_W * TO, SWIPE_MS) }
            settle()
        }
        assertEquals(SYSTEM, m.names[m.pivot])
        val row = m.rows(m.pivot).first { it.key == SettingKey.MadeUp.name }
        assertEquals("off", row.value)
        tapRow(m, page, SettingKey.MadeUp)
        settle()
        assertEquals(OverKind.Sheet, stack.overlay?.kind)
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        assertNull(stack.overlay)
        assertFalse("back changes nothing", CoreFile.fake(dir))
        assertSame(m, settingsModel())
        rule.runOnIdle { homes++ }
        settle()
        rule.runOnIdle { assertTrue(launcherModels().entries.isEmpty()) }
    }

    private fun launcher(
        music: MusicSource? = null,
        onMove: (MovePaint) -> Unit = {},
        onMenu: (Menu) -> Unit = {},
        onChromes: (Map<SettingsId, Chrome>) -> Unit = {},
        ground: Boolean = false,
        scans: Scans? = null,
        onToast: (Toast) -> Unit = {},
    ): PageStack<Screen> {
        lateinit var stack: PageStack<Screen>
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx).then(if (ground) Modifier.hostGround() else Modifier)) {
                    LauncherPages(
                        apps, { null }, home, page, 0, false, {}, music = music?.let { m -> suspend { m } }, scans = scans?.let { c -> suspend { c } },
                        onMove = onMove, onMenu = onMenu, onToast = onToast, onSettingsChromes = onChromes,
                    ) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        return stack
    }

    private fun source() = frozenFake(FakeSet.Main).let { f -> f to MusicSource(f.library, f.player, f.quickplay, f.favorites, f.playlists, f.lyrics, f.settings) }

    private fun cardSource(): Pair<MutableStateFlow<List<Root>>, MusicSource> {
        val (fake, src) = source()
        val card = MutableStateFlow(fake.library.roots.value)
        val library = object : Library by fake.library {
            override val roots: StateFlow<List<Root>> = card
        }
        return card to MusicSource(library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics, src.settings)
    }

    private fun settleSync() {
        settle()
        if (rule.mainClock.currentTime < SystemClock.uptimeMillis()) rule.mainClock.advanceTimeBy(SystemClock.uptimeMillis() - rule.mainClock.currentTime)
        val d = rule.mainClock.currentTime - SystemClock.uptimeMillis()
        if (d > 0) ShadowSystemClock.advanceBy(Duration.ofMillis(d))
    }

    private fun item(menu: Menu, word: String): Float {
        val i = menu.items.indexOf(word)
        assertTrue("premise: the sheet offers $word", i >= 0)
        val pitch = px(Tok.settingsPitch, page.ppu)
        return menu.bottomPx - px(Tok.edge, page.ppu) - (menu.items.size - i) * pitch + pitch / 2f
    }

    private fun openFolders(src: MusicSource, onMenu: (Menu) -> Unit): PageStack<Screen> {
        val stack = launcher(src, onMenu = onMenu)
        tapSettingsItem(home)
        settleSync()
        val m = settingsModel()
        repeat(m.names.indexOf(LIBRARY) - m.pivot) {
            rule.onRoot().performTouchInput { swipeLeft(A105_W * FROM, A105_W * TO, SWIPE_MS) }
            settleSync()
        }
        assertEquals("premise: the library pivot is shown", LIBRARY, m.names[m.pivot])
        tapRow(m, page, SettingKey.Folders)
        settleSync()
        assertEquals("premise: library folders is open", OverKind.Sheet, stack.overlay?.kind)
        return stack
    }

    private fun shot(): Bitmap {
        val v = rule.activity.findViewById<View>(android.R.id.content)
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(Canvas(b)) }
        return b
    }

    private val sched = TestCoroutineScheduler()

    private val links = MutableStateFlow(LINK)

    private fun scanSource(latency: Long = 0L): Pair<Fake, MusicSource> {
        val f = if (latency == 0L) frozenFake(FakeSet.Main, sched) else Fake(CoroutineScope(StandardTestDispatcher(sched)), { sched.currentTime * NANOS_MS }, FakeSet.Main, latency, LEASE_MS)
        return f to MusicSource(f.library, f.player, f.quickplay, f.favorites, f.playlists, f.lyrics, f.settings)
    }

    private fun scansOf(f: Fake) = object : Scans {
        override val link: StateFlow<Long> = links

        override suspend fun rescan(): Long = f.ask()

        override suspend fun rebuild(): Long = f.ask()
    }

    private fun libraryPivot(): SettingsModel {
        tapSettingsItem(home)
        settle()
        val m = settingsModel()
        repeat(m.names.indexOf(LIBRARY) - m.pivot) {
            rule.onRoot().performTouchInput { swipeLeft(A105_W * FROM, A105_W * TO, SWIPE_MS) }
            settle()
        }
        assertEquals("premise: the library pivot is shown", LIBRARY, m.names[m.pivot])
        return m
    }

    private fun openRescan(f: Fake, src: MusicSource, onToast: (Toast) -> Unit = {}): PageStack<Screen> {
        val stack = launcher(src, scans = scansOf(f), onToast = onToast)
        val m = libraryPivot()
        rule.mainClock.autoAdvance = false
        tapRow(m, page, SettingKey.Rescan)
        settle()
        assertTrue("premise: the rescan page is on top: ${stack.top}", stack.top is Screen.Rescan)
        shot()
        return stack
    }

    private fun rescanRow(): String = rule.runOnIdle { settingsModel().let { m -> m.rows(m.pivot).first { it.key == SettingKey.Rescan.name }.value } }

    private fun sampleRateRow(): String = rule.runOnIdle { settingsModel().let { m -> m.rows(m.pivot).first { it.key == SettingKey.SampleRate.name }.value } }

    private fun back() {
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
    }

    private fun scanEnds() {
        rule.runOnIdle { sched.advanceUntilIdle() }
        settle()
    }

    private fun failedToast(t: Toast?): Boolean = t != null && t.artist == SCAN_FAILED && t.visible(SystemClock.uptimeMillis())

    @Test
    fun aRescanLibraryTapPushesTheRescanPageOnItsNumberAndLink() {
        val (f, src) = scanSource()
        val stack = openRescan(f, src)
        val top = stack.top as Screen.Rescan
        assertEquals(f.library.scan.value.asked, top.ticket)
        assertEquals(LINK, top.link)
        assertNull(stack.overlay)
    }

    @Test
    fun aBackLeavesTheScanRunningAndTheRowReadsScanning() {
        val (f, src) = scanSource(LATENCY_MS)
        val stack = openRescan(f, src)
        back()
        rule.runOnIdle { sched.runCurrent() }
        settle()
        assertTrue("back on settings: ${stack.top}", stack.top is Screen.Settings)
        val s = f.library.scan.value
        assertTrue("the scan runs on: $s", s.running && s.done < s.asked)
        assertEquals("scanning", rescanRow())
    }

    @Test
    fun theScansEndPopsToSettingsWithTheRowsCount() {
        val (f, src) = scanSource()
        val stack = openRescan(f, src)
        scanEnds()
        val popped = framesUntil { stack.top is Screen.Settings }
        assertTrue("the end pops to settings: ${stack.top}", popped)
        val songs = runBlocking { f.library.view().page(Listing.Songs, 0, 0).total }
        assertEquals(songsLabel(songs), rescanRow())
    }

    @Test
    fun aFailedScanAfterABackToastsScanFailed() {
        var toast: Toast? = null
        val (f, src) = scanSource()
        openRescan(f, src) { toast = it }
        back()
        f.failNextScan()
        scanEnds()
        assertTrue("the failed scan toasts after the back: ${toast?.artist}", failedToast(toast))
        assertEquals("", toast?.title)
    }

    @Test
    fun aLinkChangeRemovesThePageAndAFailedScanAfterItToastsOnce() {
        var toast: Toast? = null
        val (f, src) = scanSource()
        val stack = openRescan(f, src) { toast = it }
        rule.runOnIdle { links.value = LINK + 1 }
        settle()
        assertTrue("the page goes with its player: ${stack.top}", stack.top is Screen.Settings)
        val shows = requireNotNull(toast).shows
        f.failNextScan()
        scanEnds()
        assertTrue("a failed scan with no rescan owed toasts scan failed (funeOS player/ui/app.cpp App::rescan_tick :15657-15697, v0.4.5): ${toast?.artist}", failedToast(toast))
        assertEquals("once", shows + 1, toast?.shows)
    }

    private fun holdRow(m: SettingsModel, key: SettingKey) {
        val r = m.rows(m.pivot).indexOfFirst { it.key == key.name }
        assertTrue("premise: the $key row is on the pivot", r >= 0)
        val y = px(page.board.page_contentTop, page.ppu) + m.tops(m.pivot)[r] + m.heights(m.pivot)[r] / 2
        rule.onRoot().performTouchInput { down(Offset(TAP_X, y.toFloat())) }
        rule.mainClock.advanceTimeBy(Tok.input_keyHoldMs.toLong() + FRAME, ignoreFrameDuration = true)
        rule.onRoot().performTouchInput { up() }
        settle()
    }

    @Test
    fun aRootsChangeClosesTheRebuildConfirm() {
        val (card, src) = cardSource()
        val stack = launcher(src, scans = scansOf(frozenFake(FakeSet.Main, sched)))
        holdRow(libraryPivot(), SettingKey.Rescan)
        assertEquals("premise: the rebuild confirm is open", OverKind.Dlg, stack.overlay?.kind)
        rule.runOnIdle { card.value = card.value.map { it.copy(available = !it.available) } }
        settle()
        assertNull("a roots change closes the confirm", stack.overlay)
    }

    private fun pickRebuild(f: Fake, src: MusicSource, onToast: (Toast) -> Unit = {}): Pair<PageStack<Screen>, Long> {
        lateinit var menu: Menu
        var reply = 0L
        val scans = object : Scans by scansOf(f) {
            override suspend fun rebuild(): Long = f.ask().also { reply = it }
        }
        val stack = launcher(src, onMenu = { menu = it }, scans = scans, onToast = onToast)
        holdRow(libraryPivot(), SettingKey.Rescan)
        settleSync()
        assertEquals("premise: the rebuild confirm is open", OverKind.Dlg, stack.overlay?.kind)
        val y = rowY(menu, "rebuild")
        rule.mainClock.autoAdvance = false
        rule.onRoot().performTouchInput {
            down(Offset(TAP_X, y))
            up()
        }
        settleSync()
        shot()
        return stack to reply
    }

    private fun rowY(menu: Menu, word: String): Float {
        val i = menu.items.indexOf(word)
        val fonts = createFontFamilyResolver(rule.activity)
        val measurer = TextMeasurer(fonts, Density(1f), LayoutDirection.Ltr)
        val slot = rule.runOnIdle { menu.plan(menuInk(measurer, fonts, menu, page, Density(1f), true, null)).rows.first { it.i == i } }
        return slot.top + slot.h / 2f
    }

    @Test
    fun aRebuildPickedInTheConfirmPushesTheRescanPageOnTheRepliesNumber() {
        val (f, src) = scanSource()
        val (stack, reply) = pickRebuild(f, src)
        val top = stack.top
        assertTrue("the rebuild's rescan page is on top: $top", top is Screen.Rescan)
        assertEquals(reply, (top as Screen.Rescan).ticket)
        assertNull(stack.overlay)
    }

    @Test
    fun aFailedRebuildToastsScanFailedAtItsEnd() {
        var toast: Toast? = null
        val (f, src) = scanSource()
        val (stack, _) = pickRebuild(f, src) { toast = it }
        assertTrue("premise: the rebuild's rescan page is on top: ${stack.top}", stack.top is Screen.Rescan)
        f.failNextScan()
        scanEnds()
        val toasted = framesUntil { failedToast(toast) }
        assertTrue("the failed rebuild toasts at its end: ${toast?.artist}", toasted)
    }

    @Test
    fun aBackDuringTheConfirmsCloseGivesNoRescanPage() {
        lateinit var menu: Menu
        val (f, src) = scanSource()
        var replies = 0
        val scans = object : Scans by scansOf(f) {
            override suspend fun rebuild(): Long = f.ask().also { replies++ }
        }
        val stack = launcher(src, onMenu = { menu = it }, scans = scans)
        holdRow(libraryPivot(), SettingKey.Rescan)
        settleSync()
        val confirm = stack.overlay
        assertEquals("premise: the rebuild confirm is open", OverKind.Dlg, confirm?.kind)
        val y = rowY(menu, "rebuild")
        rule.mainClock.autoAdvance = false
        rule.onRoot().performTouchInput {
            down(Offset(TAP_X, y))
            up()
        }
        rule.mainClock.advanceTimeBy(START)
        assertEquals("premise: the rebuild answered", 1, replies)
        assertTrue("premise: the confirm still closes at the back", stack.overlay === confirm && confirm?.closing == true)
        assertTrue("premise: the push has not run at the back: ${stack.pages.toList()}", stack.pages.none { it is Screen.Rescan })
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        assertTrue("a back during the close leaves no rescan page: ${stack.pages.toList()}", stack.pages.none { it is Screen.Rescan })
    }

    @Test
    fun twoAnswersLandingBeforeThePushGiveOneRescanPage() {
        val (f, src) = scanSource()
        val gate = CompletableDeferred<Unit>()
        var asked = 0
        val pagedAtAnswer = mutableListOf<Boolean>()
        lateinit var stack: PageStack<Screen>
        val scans = object : Scans by scansOf(f) {
            override suspend fun rescan(): Long {
                asked++
                gate.await()
                return f.ask().also { pagedAtAnswer += stack.pages.any { p -> p is Screen.Rescan } }
            }
        }
        stack = launcher(src, scans = scans)
        val m = libraryPivot()
        rule.mainClock.autoAdvance = false
        tapRow(m, page, SettingKey.Rescan)
        settle()
        tapRow(m, page, SettingKey.Rescan)
        settle()
        assertEquals("premise: both taps ask the player and wait for its answer", 2, asked)
        assertTrue("premise: no rescan page before the answers: ${stack.pages.toList()}", stack.pages.none { it is Screen.Rescan })
        rule.runOnUiThread { gate.complete(Unit) }
        settle()
        assertEquals("premise: the first push has not run when the second answer lands", listOf(false, false), pagedAtAnswer)
        assertEquals("one rescan page: ${stack.pages.toList()}", 1, stack.pages.count { it is Screen.Rescan })
    }

    @Test
    fun aRestoredStackEndsAtSettingsNotTheRescanPage() {
        val models = pageModels { e, p -> pageModel(e, p) }
        val stack = PageStack<Screen>(MoveForms(), { PageKind.Plain }) { MoveEnds() }
        stack.pages.add(Screen.Settings(ENTRY))
        stack.pages.add(Screen.Rescan(ENTRY + 1, TICKET, LINK))
        stack.entries = ENTRY + 2
        val bundle = with(StackSaver) { SaverScope { true }.save(StackKeep(savedStack(stack, models))) }
        val back = PageStack<Screen>(MoveForms(), { PageKind.Plain }) { MoveEnds() }
        restoreStack(back, requireNotNull(StackSaver.restore(requireNotNull(bundle))).restored, pageModels { e, p -> pageModel(e, p) }) {}
        assertEquals(listOf<Screen>(Screen.Settings(ENTRY)), back.pages.toList())
    }

    @Test
    fun anOutputTapOpensItsValueSheetWithItsWordsMarkAndEdit() {
        lateinit var menu: Menu
        val stack = launcher(source().second, onMenu = { menu = it })
        tapSettingsItem(home)
        settle()
        val m = settingsModel()
        assertEquals("premise: the output pivot is shown", OUTPUT, m.names[m.pivot])
        val row = m.rows(m.pivot).first { it.key == SettingKey.Output.name }
        tapRow(m, page, SettingKey.Output)
        settle()
        assertEquals(OverKind.Sheet, stack.overlay?.kind)
        assertEquals(row.words, menu.items)
        assertEquals(row.at, menu.mark)
        assertEquals(SettingKey.Output.name, m.editing)
    }

    @Test
    fun theSettingsSideAtAT2StartDrawsItsRows() {
        lateinit var move: MovePaint
        launcher(onMove = { move = it })
        tapSettingsItem(home)
        settle()
        val m = settingsModel()
        assertEquals("premise: the move is the T2 into settings", MoveKind.T2, move.ctx.kind)
        assertEquals("the side the T2 drew from its start holds the rows", m.rows(0).size, move.ctx.to?.paint?.count)
    }

    @Test
    fun aValueSheetOverSettingsFreezesThePageUnderIt() {
        val stack = launcher(source().second)
        tapSettingsItem(home)
        settle()
        val m = settingsModel()
        tapRow(m, page, SettingKey.Output)
        settle()
        assertEquals("premise: the value sheet is open", OverKind.Sheet, stack.overlay?.kind)
        val y0 = px(page.board.page_contentTop, page.ppu)
        val y1 = y0 + m.heights(m.pivot)[0]
        val before = shot()
        rule.runOnIdle {
            m.down(1, SystemClock.uptimeMillis())
            m.cancel(SystemClock.uptimeMillis())
            m.poke()
        }
        settle()
        val after = shot()
        for (y in y0 until y1) for (x in 0 until page.widthPx / 2) {
            assertEquals("the row under the sheet holds its look at $x, $y", before.getPixel(x, y), after.getPixel(x, y))
        }
    }

    @Test
    fun aLostOutputReadsNoAudioOutputOnSampleRate() {
        val (fake, src) = source()
        runBlocking { fake.player.play(fake.library.view().page(Listing.Songs, 0, 1).rows.map { it.id }, 0, 0) }
        launcher(src)
        tapSettingsItem(home)
        settle()
        val m = settingsModel()
        assertEquals("premise: the output pivot is shown", OUTPUT, m.names[m.pivot])
        assertTrue("premise: sample rate reads a rate while playing", sampleRateRow() != "no audio output")
        runBlocking { fake.loseOutput() }
        settle()
        assertEquals("a lost output reads no audio output on sample rate", "no audio output", sampleRateRow())
    }

    @Test
    fun theDsdOutputValueSheetClosesWhenTheDacLeaves() {
        val (fake, src) = source()
        runBlocking {
            fake.attachDac(Dac(1, 2, "s"), dop = true)
            fake.settings.update(fake.settings.sound.value.copy(output = Output.Usb))
        }
        val stack = launcher(src)
        tapSettingsItem(home)
        settle()
        val m = settingsModel()
        tapRow(m, page, SettingKey.DsdOutput)
        settle()
        assertEquals("premise: the value sheet is open", OverKind.Sheet, stack.overlay?.kind)
        assertEquals("premise: the edit is on DSD OUTPUT", SettingKey.DsdOutput.name, m.editing)
        runBlocking { fake.detachDac() }
        settle()
        assertNull(stack.overlay)
        assertFalse(m.rows(m.pivot).any { it.key == SettingKey.DsdOutput.name })
    }

    @Test
    fun aHuePickOnAccentClosesItsSheetKeepsDisplayAndTintsThePageGround() {
        lateinit var menu: Menu
        val stack = launcher(source().second, onMenu = { menu = it }, ground = true)
        tapSettingsItem(home)
        settleSync()
        val m = settingsModel()
        repeat(m.names.indexOf(DISPLAY) - m.pivot) {
            rule.onRoot().performTouchInput { swipeLeft(A105_W * FROM, A105_W * TO, SWIPE_MS) }
            settleSync()
        }
        assertEquals("premise: the display pivot is shown", DISPLAY, m.names[m.pivot])
        val x = page.widthPx - 1
        val y = page.heightPx / 2
        assertEquals("premise: under ACCENT OFF the ground is the root fill", Ink.bg.toArgb(), shot().getPixel(x, y))
        tapRow(m, page, SettingKey.Accent)
        settleSync()
        assertEquals("premise: the accent sheet is open", OverKind.Sheet, stack.overlay?.kind)
        assertTrue("premise: the sheet draws the swatches", menu.swatches.isNotEmpty())
        val i = menu.items.indexOf(HUE.toString())
        rule.runOnIdle { menu.scrollTo(i, SystemClock.uptimeMillis()) }
        settleSync()
        val measurer = TextMeasurer(createFontFamilyResolver(rule.activity), Density(1f), LayoutDirection.Ltr)
        val slot = rule.runOnIdle { menu.plan(menuInk(measurer, createFontFamilyResolver(rule.activity), menu, page, Density(1f), true, null)).rows.first { it.i == i } }
        rule.onRoot().performTouchInput {
            down(Offset(TAP_X, slot.top + slot.h / 2f))
            up()
        }
        settleSync()
        assertNull("the pick closes the sheet", stack.overlay)
        assertEquals("the page keeps display", DISPLAY, m.names[m.pivot])
        assertEquals(mapOf("accentHue" to "$HUE", "accentOff" to "off"), Prefs.of(rule.activity).values.value.filterKeys { it.startsWith("accent") })
        val band = groundBands(page.heightPx, false).first { y >= it.y0 && y < it.y1 }
        assertEquals(bandGround(band, Accent.forHue(HUE)).toArgb(), shot().getPixel(x, y))
    }

    @Test
    fun aHeldDownOnTheSettingsHeaderDuringItsT4hExitHoldsTheBack() {
        var chromes: Map<SettingsId, Chrome> = emptyMap()
        val stack = launcher(onChromes = { chromes = it })
        tapSettingsItem(home)
        settle()
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread {
            stack.back { MoveKind.T4h }
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeBy(START)
        assertEquals("premise: the settings page exits", Phase.Exit, stack.phase)
        assertEquals("premise: the exit pops settings", true, stack.turn?.popping)
        val b = rule.runOnIdle { chromes.getValue(SettingsId(SETTINGS)).headerBox() }
        rule.onRoot().performTouchInput { down(Offset((b.x0 + b.x1) / 2f, (b.y0 + b.y1) / 2f)) }
        assertTrue("the down on the header holds the back", stack.held?.target == true)
        rule.onRoot().performTouchInput { up() }
    }

    @Test
    fun aCardFolderComingBackClosesLibraryFolders() {
        lateinit var menu: Menu
        val (roots, src) = cardSource()
        val present = roots.value
        assertTrue("premise: the fake lists a present root", present.any { it.available })
        roots.value = present.map { it.copy(available = false) }
        val stack = openFolders(src) { menu = it }
        assertTrue("premise: a folder reads not present: ${menu.items}", menu.items.any { it.endsWith(NOT_PRESENT) })
        rule.runOnIdle { roots.value = present }
        settleSync()
        assertNull(stack.overlay)
    }

    @Test
    fun aCardFolderComingBackKeepsTheRemoveFolderConfirm() {
        lateinit var menu: Menu
        val (roots, src) = cardSource()
        val present = roots.value
        assertTrue("premise: the fake lists a present root", present.any { it.available })
        roots.value = present.map { it.copy(available = false) }
        val stack = openFolders(src) { menu = it }
        val remove = item(menu, "remove folder")
        rule.onRoot().performTouchInput {
            down(Offset(TAP_X, remove))
            up()
        }
        settleSync()
        assertEquals("premise: the remove folder sheet is open", "remove folder", menu.title)
        val y = item(menu, menu.items[0])
        rule.onRoot().performTouchInput {
            down(Offset(TAP_X, y))
            up()
        }
        settleSync()
        val confirm = stack.overlay
        assertEquals("premise: the remove folder confirm is open", OverKind.Dlg, confirm?.kind)
        rule.runOnIdle { roots.value = present }
        settleSync()
        assertSame(confirm, stack.overlay)
        val accept = rowY(menu, "remove")
        rule.mainClock.autoAdvance = false
        rule.onRoot().performTouchInput {
            down(Offset(TAP_X, accept))
            up()
        }
        settleSync()
        assertNull("the confirm's remove leaves no overlay up", stack.overlay)
        assertTrue("and the settings page shows: ${stack.top}", stack.top is Screen.Settings)
    }

    @Test
    fun aCardCutLeavesAQueuedOverlayOpen() {
        val stack = launcher()
        val q = Overlay(OverKind.Sheet)
        rule.runOnIdle {
            stack.open(q)
            assertTrue("premise: the open is queued", stack.holds(q))
            cutShown(stack, q)
        }
        settleSync()
        assertSame(q, stack.overlay)
    }

    private companion object {
        const val NOT_PRESENT = "(not present)"
        const val A105_W = 720
        const val A105_H = 1280
        const val SDK = 35
        const val SONGS = 1293
        const val ENTRY = 3L
        const val SETTLE = 1000L
        const val START = 32L
        const val SWIPE_MS = 120L
        const val FROM = 0.7f
        const val TO = 0.25f
        const val TAP_X = 360f
        const val TALL = 400
        const val SPOT_PX = 600
        const val HUE = 120
        const val LATENCY_MS = 100L
        const val LEASE_MS = 60_000L
        const val NANOS_MS = 1_000_000L
        const val MAX_FRAMES = 64
        const val LINK = 7L
        const val TICKET = 3L
        const val SCAN_FAILED = "scan failed"
        const val FRAME = 16L
    }
}
