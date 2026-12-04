package net.seilent.funeplayer.launcher.ui

import android.app.Activity
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.api.Library
import net.seilent.funekit.api.engine.EQ_OFF
import net.seilent.funekit.api.engine.Root
import net.seilent.funekit.fake.FakeSet
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Menu
import net.seilent.funekit.kit.Toast
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.screens.eq.EqId
import net.seilent.funekit.screens.eq.EqModel
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.PageModels
import net.seilent.funekit.screens.settings.RowsPage
import net.seilent.funekit.screens.settings.SettingsModel
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.settings.EqProvider
import net.seilent.funeplayer.ui.eq.CORRECTION_HEADER
import net.seilent.funeplayer.ui.settings.EFFECTS
import net.seilent.funeplayer.ui.settings.SettingKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class EqPageTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val window = Window(A105_W, A105_H, SDK, none, none, none, none, none)
    private val home = scale(window, Nav.None, Surface.Home)
    private val page = scale(window, Nav.None, Surface.Page)
    private val fake = frozenFake(FakeSet.Main)
    private val roots = MutableStateFlow(fake.library.roots.value)
    private val library = object : Library by fake.library {
        override val roots: StateFlow<List<Root>> = this@EqPageTest.roots
    }
    private val music = MusicSource(library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics, fake.settings, fake.eq, fake.scrobbling, correction = fake.correction)
    private lateinit var stack: PageStack<Screen>
    private lateinit var menu: Menu
    private var toastOf: Toast? = null

    private fun models(): PageModels = ViewModelProvider(rule.activity)[LauncherModels::class.java].pages

    private fun launcher(): StateRestorationTester {
        val tester = StateRestorationTester(rule)
        tester.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(null, { null }, home, page, 0, false, {}, music = { music }, onMenu = { menu = it }, onToast = { toastOf = it }) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        return tester
    }

    private fun settle() {
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.waitForIdle()
        sync()
    }

    private fun sync() {
        if (rule.mainClock.currentTime < SystemClock.uptimeMillis()) rule.mainClock.advanceTimeBy(SystemClock.uptimeMillis() - rule.mainClock.currentTime)
        val d = rule.mainClock.currentTime - SystemClock.uptimeMillis()
        if (d > 0) ShadowSystemClock.advanceBy(Duration.ofMillis(d))
    }

    private fun model(): Any? {
        val sc = requireNotNull(stack.top as? Screen.Paged) { "the top is a page" }
        return rule.runOnIdle { models()[sc.entry] }
    }

    private fun tap(x: Float, y: Float) {
        rule.onRoot().performTouchInput {
            down(Offset(x, y))
            up()
        }
    }

    private fun rowY(m: RowsPage<*>, r: Int, key: String): Float {
        assertTrue("premise: the $key row is on the pivot", r >= 0)
        val bottom = px(page.stdContentBottom, page.stdPpu)
        val h = rule.runOnIdle { m.heights(m.pivot)[r] }
        val rest = rule.runOnIdle { px(page.board.page_contentTop, page.ppu) + m.tops(m.pivot)[r] + h }
        if (rest > bottom) {
            rule.onRoot().performTouchInput { swipeUp(DRAG_FROM, DRAG_TO, DRAG_MS) }
            settle()
        }
        val rowBottom = rest - rule.runOnIdle { m.pane(m.pivot).px }
        assertTrue("premise: the $key row is on screen, $rowBottom against $bottom", rowBottom <= bottom)
        return (rowBottom - h / 2).toFloat()
    }

    private fun tapAt(m: RowsPage<*>, r: Int, key: String) {
        tap(TAP_X, rowY(m, r, key))
        settle()
    }

    private fun tapRow(m: SettingsModel, key: SettingKey) = tapAt(m, rule.runOnIdle { m.rows(m.pivot).indexOfFirst { it.key == key.name } }, key.name)

    private fun tapRow(m: EqModel, key: String) = tapAt(m, rule.runOnIdle { m.rows(m.pivot).indexOfFirst { it.key == key } }, key)

    private fun hold(x: Float, y: Float) {
        rule.onRoot().performTouchInput { down(Offset(x, y)) }
        rule.mainClock.advanceTimeBy(Tok.input_keyHoldMs.toLong() + FRAME, ignoreFrameDuration = true)
        rule.onRoot().performTouchInput { up() }
        settle()
    }

    private fun holdRow(m: EqModel, key: String) = hold(TAP_X, rowY(m, rule.runOnIdle { m.rows(m.pivot).indexOfFirst { it.key == key } }, key))

    private fun field() = rule.onNode(hasSetTextAction())

    private fun fieldText(): String = field().fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun type(t: String) {
        field().performTextReplacement(t)
        settle()
    }

    private fun done() {
        field().performImeAction()
        settle()
    }

    private fun item(word: String): Float {
        val i = menu.items.indexOf(word)
        assertTrue("premise: the sheet offers $word", i >= 0)
        val pitch = px(Tok.settingsPitch, page.ppu)
        return menu.bottomPx - px(Tok.edge, page.ppu) - (menu.items.size - i) * pitch + pitch / 2f
    }

    private fun openSettingsEffects(): SettingsModel {
        rule.runOnIdle { stack.push(Screen.Settings(stack.entry()), MoveKind.T2) }
        settle()
        val m = model() as SettingsModel
        repeat(m.names.indexOf(EFFECTS) - m.pivot) {
            rule.onRoot().performTouchInput { swipeLeft(A105_W * FROM, A105_W * TO, SWIPE_MS) }
            settle()
        }
        assertEquals("premise: the effects pivot is shown", EFFECTS, m.names[m.pivot])
        return m
    }

    private fun openEq(): EqModel {
        rule.runOnIdle { stack.push(Screen.Eq(stack.entry()), MoveKind.T3) }
        settle()
        return model() as EqModel
    }

    private fun openCorrection(): EqModel {
        rule.runOnIdle { stack.push(Screen.Eq(stack.entry(), EqId(CORRECTION_HEADER)), MoveKind.T3) }
        settle()
        return model() as EqModel
    }

    private fun keys(m: EqModel): List<String> = rule.runOnIdle { m.rows(m.pivot).map { it.key } }

    private fun exportAsk(): Intent {
        runBlocking { fake.eq.import(ROOM, AUTOEQ) }
        launcher()
        val m = openEq()
        tapRow(m, "eq:ExportPreset")
        return requireNotNull(shadowOf(rule.activity).nextStartedActivityForResult).intent
    }

    private fun answer(asked: Intent, size: Long, out: OutputStream): EqProvider {
        val p = Robolectric.buildContentProvider(EqProvider::class.java).create(DOCS).get()
        p.answer = { cols ->
            if (cols?.single() == OpenableColumns.SIZE) {
                MatrixCursor(arrayOf(OpenableColumns.SIZE)).apply { addRow(arrayOf(size)) }
            } else {
                MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(EXPORTED)) }
            }
        }
        val uri = Uri.parse("content://$DOCS/document/1")
        shadowOf(rule.activity.contentResolver).registerOutputStream(uri, out)
        rule.runOnIdle { shadowOf(rule.activity).receiveResult(asked, Activity.RESULT_OK, Intent().setData(uri)) }
        return p
    }

    private val failing = object : OutputStream() {
        override fun write(b: Int) = throw IOException("no space")
    }

    private fun cardOut() {
        roots.value = roots.value.map { it.copy(available = false) }
    }

    private fun cardBack() {
        roots.value = fake.library.roots.value
    }

    @Test
    fun aTapOnEqPushesTheEqPageWithT3AndABackPopsItWithT4() {
        launcher()
        val s = openSettingsEffects()
        tapRow(s, SettingKey.Eq)
        assertEquals(MoveKind.T3, stack.move.kind)
        assertEquals(Phase.Rest, stack.phase)
        assertTrue("the top is the eq page: ${stack.top}", stack.top is Screen.Eq)
        assertTrue(model() is EqModel)
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        assertEquals(MoveKind.T4, stack.move.kind)
        assertTrue("the back lands on settings: ${stack.top}", stack.top is Screen.Settings)
    }

    @Test
    fun theEqPageListsTheEnginesRowsAndAProfilePickSendsIt() {
        runBlocking { fake.eq.import(ROOM, AUTOEQ) }
        launcher()
        val m = openEq()
        assertEquals(listOf("eq:On", "eq:Profile", "eq:DeletePreset", "eq:RenamePreset", "eq:ExportPreset", "eq:Import", "eq:Preamp", "eq:Peak", "eq:Band:0", "eq:AddBand"), keys(m))
        tapRow(m, "eq:Profile")
        assertEquals(OverKind.Sheet, stack.overlay?.kind)
        assertEquals(listOf(EQ_OFF, ROOM, "custom"), menu.items)
        assertEquals(1, menu.mark)
        tap(TAP_X, item(EQ_OFF))
        settle()
        assertEquals(EQ_OFF, fake.eq.view.value.key)
        assertEquals(listOf("eq:On", "eq:Profile", "eq:Import"), keys(m))
    }

    @Test
    fun renamePresetOpensTheEntryWithTheNameAndRenames() {
        runBlocking { fake.eq.import(ROOM, AUTOEQ) }
        launcher()
        val m = openEq()
        tapRow(m, "eq:RenamePreset")
        assertEquals("rename preset opens the typed entry", OverKind.Keyboard, stack.overlay?.kind)
        assertEquals("the field holds the preset's name", ROOM, fieldText())
        type(HALL)
        done()
        assertNull("the done closes the entry", stack.overlay)
        assertEquals(listOf(HALL), fake.eq.view.value.presets)
        assertEquals("the shown preset takes the new name", HALL, fake.eq.view.value.key)
    }

    @Test
    fun aRenameOnTheCorrectionPageMovesTheUserSlotToo() {
        runBlocking {
            fake.eq.import(ROOM, AUTOEQ)
            fake.correction.pick(ROOM)
        }
        launcher()
        val m = openCorrection()
        tapRow(m, "correction eq:RenamePreset")
        assertEquals("the correction page's rename opens the typed entry", OverKind.Keyboard, stack.overlay?.kind)
        type(HALL)
        done()
        assertEquals("the correction stage takes the new name", HALL, fake.correction.view.value.key)
        assertEquals("the eq stage on the same preset moves too", HALL, fake.eq.view.value.key)
    }

    @Test
    fun aHeldPreampTypesAValue() {
        runBlocking { fake.eq.import(ROOM, AUTOEQ) }
        launcher()
        val m = openEq()
        holdRow(m, "eq:Preamp")
        assertEquals("premise: the hold opens the preamp sheet", listOf(TYPE_VALUE), menu.items)
        tap(TAP_X, item(TYPE_VALUE))
        settle()
        assertEquals("type value opens the typed entry", OverKind.Keyboard, stack.overlay?.kind)
        type(PREAMP_TYPED)
        done()
        assertEquals("the typed preamp is sent", PREAMP_10, fake.eq.view.value.shown?.preamp10)
    }

    @Test
    fun aHeldBandFieldTypesAValueAndReturnsToTheBandSheet() {
        runBlocking { fake.eq.import(ROOM, AUTOEQ) }
        launcher()
        val m = openEq()
        tapRow(m, "eq:Band:0")
        assertEquals("premise: the band sheet is up", BAND_FIELDS, menu.items)
        hold(TAP_X, item(GAIN))
        assertEquals("the held field opens the typed entry", OverKind.Keyboard, stack.overlay?.kind)
        type(GAIN_TYPED)
        done()
        assertEquals("the typed gain is sent", GAIN_10, fake.eq.view.value.shown?.filters?.first()?.gain10)
        assertEquals("the band sheet returns", OverKind.Sheet, stack.overlay?.kind)
        assertEquals(BAND_FIELDS, menu.items)
    }

    @Test
    fun theImportRowAsksTheDocumentPicker() {
        launcher()
        val m = openEq()
        tapRow(m, "eq:Import")
        val asked = shadowOf(rule.activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, asked?.intent?.action)
    }

    @Test
    fun anImportedFileShowsItsPresetAndTheEqRowReadsItsName() {
        val file = File(RuntimeEnvironment.getApplication().cacheDir, FILE).also { it.writeText(AUTOEQ) }
        launcher()
        val s = openSettingsEffects()
        tapRow(s, SettingKey.Eq)
        val m = model() as EqModel
        tapRow(m, "eq:Import")
        val asked = requireNotNull(shadowOf(rule.activity).nextStartedActivityForResult)
        rule.runOnIdle { shadowOf(rule.activity).receiveResult(asked.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file))) }
        rule.waitUntil(WAIT_MS) { fake.eq.view.value.key == ROOM }
        settle()
        assertEquals(listOf(ROOM), fake.eq.view.value.presets)
        assertTrue("the preset's rows show: ${keys(m)}", keys(m).containsAll(listOf("eq:DeletePreset", "eq:Preamp", "eq:Band:0")))
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        val row = rule.runOnIdle { s.rows(s.pivot).first { it.key == SettingKey.Eq.name } }
        assertEquals(ROOM, row.value)
    }

    @Test
    fun aCardFolderComingBackClosesTheProfileSheet() {
        assertTrue("premise: the fake lists a present root", fake.library.roots.value.any { it.available })
        launcher()
        rule.runOnIdle { cardOut() }
        settle()
        val m = openEq()
        tapRow(m, "eq:Profile")
        assertEquals("premise: the profile sheet is open", OverKind.Sheet, stack.overlay?.kind)
        rule.runOnIdle { cardBack() }
        settle()
        assertNull(stack.overlay)
    }

    @Test
    fun aCardFolderGoingOutKeepsTheProfileSheet() {
        assertTrue("premise: the fake lists a present root", fake.library.roots.value.any { it.available })
        launcher()
        val m = openEq()
        tapRow(m, "eq:Profile")
        val sheet = stack.overlay
        assertEquals("premise: the profile sheet is open", OverKind.Sheet, sheet?.kind)
        rule.runOnIdle { cardOut() }
        settle()
        assertSame(sheet, stack.overlay)
    }

    @Test
    fun anEqPageInTheStackRestoresAfterARecreate() {
        val tester = launcher()
        openEq()
        rule.runOnIdle { rule.activity.viewModelStore.clear() }
        tester.emulateSavedInstanceStateRestore()
        settle()
        assertTrue("the restored top is the eq page: ${stack.top}", stack.top is Screen.Eq)
        assertTrue(model() is EqModel)
    }

    @Test
    fun aTapOnCorrectionEqPushesTheCorrectionPageWithT3() {
        launcher()
        val s = openSettingsEffects()
        tapRow(s, SettingKey.Correction)
        assertEquals(MoveKind.T3, stack.move.kind)
        assertEquals("the top is the correction page: ${stack.top}", EqId(CORRECTION_HEADER), (stack.top as? Screen.Eq)?.page)
        assertTrue(model() is EqModel)
    }

    @Test
    fun theCorrectionPageListsAndSendsTheCorrectionStage() {
        runBlocking { fake.eq.import(ROOM, AUTOEQ) }
        launcher()
        val s = openSettingsEffects()
        tapRow(s, SettingKey.Correction)
        val m = model() as EqModel
        assertEquals(listOf("correction eq:On", "correction eq:Profile", "correction eq:Import"), keys(m))
        tapRow(m, "correction eq:Profile")
        assertEquals(listOf(EQ_OFF, ROOM, "custom"), menu.items)
        tap(TAP_X, item("custom"))
        settle()
        assertEquals("custom", fake.correction.view.value.key)
        assertEquals("the eq stage keeps its key", ROOM, fake.eq.view.value.key)
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        val rows = rule.runOnIdle { s.rows(s.pivot).associate { it.key to it.value } }
        assertEquals(listOf("custom", ROOM), listOf(rows[SettingKey.Correction.name], rows[SettingKey.Eq.name]))
    }

    @Test
    fun anImportFromTheCorrectionPageReachesTheCorrectionStageAcrossARecreate() {
        val file = File(RuntimeEnvironment.getApplication().cacheDir, FILE).also { it.writeText(AUTOEQ) }
        val tester = launcher()
        val m = openCorrection()
        tapRow(m, "correction eq:Import")
        val asked = requireNotNull(shadowOf(rule.activity).nextStartedActivityForResult)
        tester.emulateSavedInstanceStateRestore()
        settle()
        rule.runOnIdle { shadowOf(rule.activity).receiveResult(asked.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file))) }
        rule.waitUntil(WAIT_MS) { fake.correction.view.value.key == ROOM }
        assertEquals("the eq stage stays off", EQ_OFF, fake.eq.view.value.key)
    }

    @Test
    fun aCorrectionPageInTheStackRestoresAfterARecreate() {
        val tester = launcher()
        openCorrection()
        rule.runOnIdle { rule.activity.viewModelStore.clear() }
        tester.emulateSavedInstanceStateRestore()
        settle()
        assertEquals("the restored top is the correction page: ${stack.top}", EqId(CORRECTION_HEADER), (stack.top as? Screen.Eq)?.page)
        assertTrue(model() is EqModel)
    }

    @Test
    fun theExportRowLaunchesTheSavePickerWithTheSuggestedName() {
        val asked = exportAsk()
        assertEquals(listOf(Intent.ACTION_CREATE_DOCUMENT, PLAIN, EXPORTED), listOf(asked.action, asked.type, asked.getStringExtra(Intent.EXTRA_TITLE)))
    }

    @Test
    fun aWrittenExportToastsExportedOverItsName() {
        val asked = exportAsk()
        val out = ByteArrayOutputStream()
        answer(asked, 0, out)
        rule.waitUntil(WAIT_MS) { toastOf?.artist == "exported" }
        assertEquals(ROOM, toastOf?.title)
        assertTrue(out.toString(Charsets.UTF_8.name()), out.toString(Charsets.UTF_8.name()).startsWith("Preamp: "))
    }

    @Test
    fun aFailedWriteRemovesTheDocumentAndToastsCardNotAvailable() {
        val asked = exportAsk()
        val p = answer(asked, 0, failing)
        rule.waitUntil(WAIT_MS) { toastOf?.artist == "card not available" }
        assertEquals(listOf(DELETE), p.calls)
    }

    @Test
    fun aFailedWriteOverAnExistingDocumentKeepsIt() {
        val asked = exportAsk()
        val p = answer(asked, HELD, failing)
        rule.waitUntil(WAIT_MS) { toastOf?.artist == "card not available" }
        assertEquals(emptyList<String>(), p.calls)
    }

    private companion object {
        const val A105_W = 720
        const val A105_H = 1280
        const val SDK = 35
        const val SETTLE = 1000L
        const val SWIPE_MS = 120L
        const val WAIT_MS = 5_000L
        const val FROM = 0.7f
        const val TO = 0.25f
        const val TAP_X = 360f
        const val DRAG_FROM = 1000f
        const val DRAG_TO = 400f
        const val DRAG_MS = 600L
        const val ROOM = "Room One"
        const val HALL = "Hall"
        const val TYPE_VALUE = "type value"
        const val GAIN = "gain"
        const val PREAMP_TYPED = "-6"
        const val PREAMP_10 = -60
        const val GAIN_TYPED = "4"
        const val GAIN_10 = 40
        const val FRAME = 16L
        val BAND_FIELDS = listOf("type", "frequency", GAIN, "q")
        const val FILE = "Room One.txt"
        const val EXPORTED = "Room One ParametricEQ.txt"
        const val PLAIN = "text/plain"
        const val DOCS = "net.seilent.funeplayer.eqdocs"
        const val DELETE = "android:deleteDocument"
        const val HELD = 12L
        const val AUTOEQ = "Preamp: -3 dB\nFilter 1: ON PK Fc 1000 Hz Gain 2 dB Q 1.41\n"
    }
}
