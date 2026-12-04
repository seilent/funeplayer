package net.seilent.funeplayer.settings

import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.api.Disconnected
import net.seilent.funekit.api.Eq
import net.seilent.funekit.api.EqResult
import net.seilent.funekit.api.engine.EQ_CUSTOM
import net.seilent.funekit.api.engine.EQ_OFF
import net.seilent.funekit.api.engine.EqAnswer
import net.seilent.funekit.api.engine.EqFilter
import net.seilent.funekit.api.engine.EqFilterType
import net.seilent.funekit.api.engine.EqLevels
import net.seilent.funekit.api.engine.EqPart
import net.seilent.funekit.api.engine.EqView
import net.seilent.funekit.fake.FakeSet
import net.seilent.funekit.screens.eq.EqActs
import net.seilent.funekit.screens.eq.EqBand
import net.seilent.funekit.screens.eq.EqBandType
import net.seilent.funekit.screens.eq.EqChoice
import net.seilent.funekit.screens.eq.EqEntry
import net.seilent.funekit.screens.eq.EqField
import net.seilent.funekit.screens.eq.EqKind
import net.seilent.funekit.screens.eq.EqOutcome
import net.seilent.funekit.screens.eq.EqPivot
import net.seilent.funekit.screens.eq.EqRowsPane
import net.seilent.funekit.screens.eq.EqSaved
import net.seilent.funekit.screens.host.TypedAsk
import net.seilent.funekit.screens.music.nowplaying.AdjustHud
import net.seilent.funekit.screens.settings.FieldSheet
import net.seilent.funekit.screens.settings.RowAdjust
import net.seilent.funekit.screens.settings.SettingSheet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.ui.eq.EngineEq
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EngineEqTest {
    private class Held(private val inner: Eq, private val fails: Exception? = null) : Eq by inner {
        val gate = CompletableDeferred<Unit>()

        override suspend fun preamp(preamp10: Int): EqResult {
            gate.await()
            fails?.let { throw it }
            return inner.preamp(preamp10)
        }

        override suspend fun filter(index: Int, part: EqPart, value: Int): EqResult {
            gate.await()
            fails?.let { throw it }
            return inner.filter(index, part, value)
        }

        override suspend fun import(name: String, text: String): EqResult {
            gate.await()
            fails?.let { throw it }
            return inner.import(name, text)
        }

        override suspend fun save(): EqResult {
            gate.await()
            fails?.let { throw it }
            return inner.save()
        }
    }

    private class Told(inner: Eq, private val told: EqResult) : Eq by inner {
        override suspend fun on(on: Boolean): EqResult = told

        override suspend fun preamp(preamp10: Int): EqResult = told

        override suspend fun save(): EqResult = told

        override suspend fun resetCustom(): EqResult = told

        override suspend fun import(name: String, text: String): EqResult = told

        override suspend fun rename(key: String, name: String): EqResult = told
    }

    private val fake = frozenFake(FakeSet.Main)
    private val view = mutableStateOf(EqView())
    private val toasts = mutableListOf<Pair<String, String>>()
    private val logs = mutableListOf<String>()
    private var picks = 0
    private val saves = mutableListOf<Pair<String, String>>()
    private val asks = mutableListOf<TypedAsk>()

    private fun engine(eq: Eq? = fake.eq, correction: Boolean = false): EngineEq {
        sync()
        return EngineEq(correction, { eq }, view, { b -> runBlocking { b() } }, { picks++ }, { name, text -> saves += name to text }, { title, line -> toasts += title to line }, { logs += it }) {
            asks += it
            true
        }
    }

    private val acts = object : EqActs {
        override fun now(): Long = 0

        override fun sheet(sheet: SettingSheet, pick: (Int) -> Boolean, closed: () -> Unit, keep: Boolean): Boolean = false

        override fun fields(sheet: FieldSheet): Boolean = false

        override fun adjust(make: (AdjustHud, (Boolean) -> Unit) -> RowAdjust): Boolean = false

        override fun focus(key: String) {}

        override fun toast(line1: String, line2: String) {
            toasts += line1 to line2
        }

        override fun close() {}

        override fun handOff() {}

        override fun launch(block: suspend () -> Unit) = runBlocking { block() }
    }

    private fun sync() {
        view.value = fake.eq.view.value
    }

    private fun setup(block: suspend Eq.() -> Unit) {
        runBlocking { fake.eq.block() }
        sync()
    }

    private fun <T> sent(block: suspend () -> T): T = runBlocking { block() }.also { sync() }

    private fun EngineEq.pivot(): EqPivot = pivots.value.single()

    private fun EngineEq.kinds(): List<EqKind> = pivot().rows.map { it.kind }

    private fun EngineEq.value(kind: EqKind): String = pivot().rows.first { it.kind == kind }.value

    @Test
    fun theCorrectionSupplierMarksItsPivot() {
        val p = engine(fake.correction, correction = true).pivot()
        assertEquals(listOf<Any>("correction eq", true), listOf(p.slot, p.correction))
        val u = engine().pivot()
        assertEquals(listOf<Any>("eq", false), listOf(u.slot, u.correction))
    }

    @Test
    fun customFromAPresetListsUpdatePresetWithItsName() {
        setup {
            import(ROOM, AUTOEQ)
            preamp(PREAMP)
        }
        val e = engine()
        assertEquals(listOf(EqKind.SavePreset, EqKind.UpdatePreset, EqKind.ResetCustom), e.kinds().drop(2).take(3))
        assertEquals(ROOM, e.value(EqKind.UpdatePreset))
    }

    @Test
    fun customWithNoOriginListsNoUpdate() {
        setup { pick(EQ_CUSTOM) }
        val e = engine()
        assertFalse(EqKind.UpdatePreset in e.kinds())
        assertFalse(EqKind.ExportPreset in e.kinds())
    }

    @Test
    fun aPresetListsExportPresetAfterDelete() {
        setup { import(ROOM, AUTOEQ) }
        val e = engine()
        assertEquals(listOf(EqKind.DeletePreset, EqKind.RenamePreset, EqKind.ExportPreset), e.kinds().drop(2).take(3))
        assertFalse(EqKind.UpdatePreset in e.kinds())
    }

    @Test
    fun anUpdateSendsTheOriginName() {
        setup {
            import(ROOM, AUTOEQ)
            preamp(PREAMP)
        }
        val e = engine()
        assertEquals(EqOutcome.Done, sent { e.update(SLOT, ROOM) })
        assertEquals(ROOM, fake.eq.view.value.key)
        assertEquals(PREAMP, fake.eq.view.value.shown?.preamp10)
        assertEquals(ROOM, e.value(EqKind.Profile))
    }

    @Test
    fun exportAsksTheEngineThenSaveFile() {
        setup { import(ROOM, AUTOEQ) }
        val e = engine()
        e.export(SLOT)
        val (name, text) = saves.single()
        assertEquals("$ROOM ParametricEQ.txt", name)
        assertTrue(text, text.startsWith("Preamp: "))
        assertEquals(emptyList<Pair<String, String>>(), toasts)
    }

    @Test
    fun aRefusedExportCallsNoSaveFile() {
        setup { import(ROOM, AUTOEQ) }
        val e = engine()
        runBlocking { fake.eq.delete(ROOM) }
        e.export(SLOT)
        assertEquals(emptyList<Pair<String, String>>(), saves)
        assertEquals("a refusal toasts nothing", emptyList<Pair<String, String>>(), toasts)
    }

    @Test
    fun offListsEqProfileAndImportOnly() {
        val e = engine()
        assertEquals(SLOT, e.pivot().slot)
        assertEquals("", e.pivot().name)
        assertEquals(listOf(EqKind.On, EqKind.Profile, EqKind.Import), e.kinds())
        assertEquals("on", e.value(EqKind.On))
        assertEquals(EQ_OFF, e.value(EqKind.Profile))
        assertEquals(EQ_OFF, e.current(SLOT, EqKind.Profile))
    }

    @Test
    fun aPresetListsDeletePreampItsBandsAndAddAndRemoveBand() {
        setup {
            pick(EQ_CUSTOM)
            add(LOW)
            save()
        }
        val e = engine()
        assertEquals(
            listOf(
                EqKind.On, EqKind.Profile, EqKind.DeletePreset, EqKind.RenamePreset, EqKind.ExportPreset, EqKind.Import, EqKind.Preamp, EqKind.Peak, EqKind.Band, EqKind.Band, EqKind.AddBand,
                EqKind.RemoveBand,
            ),
            e.kinds(),
        )
        assertEquals(PRESET_1, e.value(EqKind.Profile))
        val low = e.pivot().bands[1]
        assertEquals(listOf(EqBandType.Peak, EqBandType.LowShelf), e.pivot().bands.map { it.type })
        assertEquals(listOf(LOW.milliHz, LOW.gain10, LOW.q100), listOf(low.milliHz, low.gain10, low.q100))
    }

    @Test
    fun customListsSaveAndResetCustomAndNoDelete() {
        setup { pick(EQ_CUSTOM) }
        val e = engine()
        assertEquals(
            listOf(EqKind.On, EqKind.Profile, EqKind.SavePreset, EqKind.ResetCustom, EqKind.Import, EqKind.Preamp, EqKind.Peak, EqKind.Band, EqKind.AddBand),
            e.kinds(),
        )
        assertEquals(EQ_CUSTOM, e.value(EqKind.Profile))
        assertFalse(EqKind.DeletePreset in e.kinds())
    }

    @Test
    fun aSaveMovesThePivotToTheNewPreset() {
        setup {
            pick(EQ_CUSTOM)
            preamp(PREAMP)
        }
        val e = engine()
        assertEquals(EqSaved(EqOutcome.Done, PRESET_1), sent { e.save(SLOT) })
        assertEquals(PRESET_1, e.value(EqKind.Profile))
        assertEquals(PRESET_1, e.current(SLOT, EqKind.Profile))
        assertTrue(EqKind.DeletePreset in e.kinds())
        assertFalse(EqKind.SavePreset in e.kinds())
    }

    @Test
    fun aFailedSaveAnswersTheEnginesNameAndToastsNothing() {
        setup { pick(EQ_CUSTOM) }
        val e = engine(Told(fake.eq, EqResult(EqAnswer.Failed, PRESET_1)))
        assertEquals(EqSaved(EqOutcome.Failed, PRESET_1), sent { e.save(SLOT) })
        assertTrue("the pane toasts it", toasts.isEmpty())
    }

    @Test
    fun theBandsListWhileEqIsOff() {
        setup {
            import(ROOM, AUTOEQ)
            on(false)
        }
        val e = engine()
        assertEquals("off", e.value(EqKind.On))
        assertEquals(listOf(EqKind.On, EqKind.Profile, EqKind.DeletePreset, EqKind.RenamePreset, EqKind.ExportPreset, EqKind.Import, EqKind.Preamp, EqKind.Band, EqKind.AddBand), e.kinds())
    }

    @Test
    fun aMissingPresetReadsMissingAndListsNoBands() {
        val e = engine()
        view.value = EqView(key = ROOM, missing = true)
        assertEquals("$ROOM (missing)", e.value(EqKind.Profile))
        assertEquals(listOf(EqKind.On, EqKind.Profile, EqKind.Import), e.kinds())
        assertTrue(e.pivot().bands.isEmpty())
    }

    @Test
    fun addBandStopsAtTenAndRemoveBandStartsAtTwo() {
        setup { pick(EQ_CUSTOM) }
        val e = engine()
        assertTrue(EqKind.AddBand in e.kinds())
        assertFalse(EqKind.RemoveBand in e.kinds())
        assertEquals(EqOutcome.Done, sent { e.add(SLOT, LOW_BAND) })
        assertTrue(EqKind.AddBand in e.kinds() && EqKind.RemoveBand in e.kinds())
        repeat(BANDS - 2) { sent { e.add(SLOT, LOW_BAND) } }
        assertEquals(BANDS, e.pivot().bands.size)
        assertFalse(EqKind.AddBand in e.kinds())
        assertTrue(EqKind.RemoveBand in e.kinds())
    }

    @Test
    fun theProfileChoicesAreOffThePresetsInOrderThenCustom() {
        setup {
            import("Preset 10", AUTOEQ)
            import("Preset 2", AUTOEQ)
        }
        val e = engine()
        assertEquals(listOf(EQ_OFF, "Preset 2", "Preset 10", EQ_CUSTOM).map { EqChoice(it, it) }, e.choices(SLOT, EqKind.Profile))
    }

    @Test
    fun cappedLevelsListTotalAndPeakGainInTheirPlaces() {
        setup { import(ROOM, AUTOEQ) }
        val e = engine()
        val capped = EqLevels(level = CAPPED, rateHz = RATE)
        view.value = view.value.copy(levels = capped)
        assertEquals(
            listOf(EqKind.On, EqKind.Profile, EqKind.DeletePreset, EqKind.RenamePreset, EqKind.ExportPreset, EqKind.Import, EqKind.Preamp, EqKind.Total, EqKind.Peak, EqKind.Band, EqKind.AddBand),
            e.kinds(),
        )
        assertEquals(capped, e.pivot().levels)
    }

    @Test
    fun aSendIsLaidOverTheViewUntilItsAnswer() = runBlocking {
        setup { pick(EQ_CUSTOM) }
        val held = Held(fake.eq)
        val e = engine(held)
        val answer = async(start = CoroutineStart.UNDISPATCHED) { e.preamp(SLOT, PREAMP) }
        assertEquals(PREAMP, e.pivot().preamp10)
        held.gate.complete(Unit)
        assertEquals(EqOutcome.Done, answer.await())
        sync()
        assertEquals(PREAMP, e.pivot().preamp10)
    }

    @Test
    fun aSendWhileThePlayerIsGoneAnswersFailedLogsAndDropsItsLay() = runBlocking {
        setup { pick(EQ_CUSTOM) }
        val held = Held(fake.eq, Disconnected())
        val e = engine(held)
        val answer = async(start = CoroutineStart.UNDISPATCHED) { e.preamp(SLOT, PREAMP) }
        assertEquals(PREAMP, e.pivot().preamp10)
        held.gate.complete(Unit)
        assertEquals(EqOutcome.Failed, answer.await())
        assertEquals(0, e.pivot().preamp10)
        assertEquals(EqSaved(EqOutcome.Failed, ""), e.save(SLOT))
        assertEquals(List(2) { "eq: player disconnected" }, logs)
    }

    @Test
    fun aSendThatFailsOutsideTheSeamFailsPlainly() {
        setup { pick(EQ_CUSTOM) }
        val broken = IllegalStateException(GONE)
        val held = Held(fake.eq, broken)
        val e = engine(held)
        held.gate.complete(Unit)
        assertSame(broken, assertThrows(IllegalStateException::class.java) { runBlocking { e.preamp(SLOT, PREAMP) } })
        assertEquals(0, e.pivot().preamp10)
        assertTrue(logs.isEmpty())
    }

    @Test
    fun aBandSendLaysItsFieldOnItsBandAloneUntilItsAnswer() = runBlocking {
        setup {
            pick(EQ_CUSTOM)
            add(LOW)
        }
        val held = Held(fake.eq)
        val e = engine(held)
        val answer = async(start = CoroutineStart.UNDISPATCHED) { e.band(SLOT, 0, EqField.Type, EqBandType.HighShelf.ordinal) }
        assertEquals(listOf(EqBandType.HighShelf, EqBandType.LowShelf), e.pivot().bands.map { it.type })
        held.gate.complete(Unit)
        assertEquals(EqOutcome.Done, answer.await())
        sync()
        assertEquals(listOf(EqFilterType.HighShelf, EqFilterType.LowShelf), fake.eq.view.value.shown?.filters?.map { it.type })
        assertEquals(listOf(EqBandType.HighShelf, EqBandType.LowShelf), e.pivot().bands.map { it.type })
    }

    @Test
    fun eachAnswerMapsToItsOutcome() {
        val pairs = listOf(
            EqAnswer.Done to EqOutcome.Done, EqAnswer.Refused to EqOutcome.Refused, EqAnswer.NoSpace to EqOutcome.NoSpace,
            EqAnswer.Failed to EqOutcome.Failed,
        )
        for ((a, o) in pairs) assertEquals(o, sent { engine(Told(fake.eq, EqResult(a))).on(SLOT, false) })
    }

    @Test
    fun anEditThatKeptCustomToastsCustomSaved() {
        setup {
            pick(EQ_CUSTOM)
            preamp(PREAMP)
            import(ROOM, AUTOEQ)
        }
        val e = engine()
        assertEquals(EqOutcome.Done, sent { e.preamp(SLOT, PREAMP * 2) })
        assertEquals(listOf("custom saved" to PRESET_1), toasts)
        assertEquals(EQ_CUSTOM, e.value(EqKind.Profile))
    }

    @Test
    fun aKeptCurveThatFailedToastsPresetNotSaved() {
        setup { import(ROOM, AUTOEQ) }
        val e = engine(Told(fake.eq, EqResult(EqAnswer.Failed, PRESET_1)))
        assertEquals(EqOutcome.Failed, sent { e.preamp(SLOT, PREAMP) })
        assertEquals(listOf("preset not saved" to PRESET_1), toasts)
    }

    @Test
    fun aRefusedResetToastsCustomNotReset() {
        setup { pick(EQ_CUSTOM) }
        val e = engine(Told(fake.eq, EqResult(EqAnswer.Refused)))
        assertEquals(EqOutcome.Refused, sent { e.resetCustom(SLOT) })
        assertEquals(listOf("custom not reset" to ""), toasts)
    }

    @Test
    fun aFittingImportShowsNothing() {
        val e = engine(Told(fake.eq, EqResult(EqAnswer.Fitting)))
        e.imported(TILT, GRAPHIC)
        assertTrue(toasts.isEmpty())
    }

    @Test
    fun aListedPresetListsDeleteThenRename() {
        setup { import(ROOM, AUTOEQ) }
        val e = engine()
        val k = e.kinds()
        assertEquals(EqKind.RenamePreset, k[k.indexOf(EqKind.DeletePreset) + 1])
        assertTrue(e.hasEntry(SLOT))
        assertTrue(e.entry(EqEntry(RENAME, ROOM, true, "", "", 0, 1, NAME_MAX, { null }, {})))
        assertEquals(listOf(RENAME to ROOM), asks.map { it.title to it.start })
        setup { pick(EQ_CUSTOM) }
        assertFalse("custom lists no rename", EqKind.RenamePreset in e.kinds())
    }

    @Test
    fun aNameAnotherPresetHoldsInAnyCaseIsRefusedBeforeTheCall() {
        setup {
            import(ROOM, AUTOEQ)
            import(TILT, OTHER)
        }
        val e = engine()
        assertEquals("name taken", e.renameRefusal(SLOT, ROOM, TILT))
        assertEquals("name taken", e.renameRefusal(SLOT, ROOM, TILT.uppercase()))
        assertNull("the name unchanged passes", e.renameRefusal(SLOT, ROOM, ROOM))
        assertNull("the preset's own name in another case passes", e.renameRefusal(SLOT, ROOM, ROOM.uppercase()))
        assertNull(e.renameRefusal(SLOT, ROOM, HALL))
    }

    @Test
    fun aNameNotAllowedIsRefusedBeforeTheCall() {
        setup { import(ROOM, AUTOEQ) }
        val e = engine()
        for (bad in listOf("", "off", "Flat", "CUSTOM", "a/b", " lead", "trail ", ".dot", "Room ParametricEQ", "Room GraphicEQ", "a\u0001b", "a\u007f", "x".repeat(NAME_MAX + 1), "\uD800")) {
            assertEquals(bad, "name not allowed", e.renameRefusal(SLOT, ROOM, bad))
        }
        for (good in listOf("Room.", "A\\B", "A:B", "x".repeat(NAME_MAX))) assertNull(good, e.renameRefusal(SLOT, ROOM, good))
    }

    @Test
    fun aTakenAnswerAsksAgainOnTheTypedName() {
        setup { import(ROOM, AUTOEQ) }
        val e = engine(Told(fake.eq, EqResult(EqAnswer.Taken)))
        val pane = EqRowsPane(SLOT, e)
        val p = pane.pivots.value.single()
        val line = p.rows.first { it.key == "$SLOT:${EqKind.RenamePreset}" }
        assertTrue(pane.tap(p.name, line, acts))
        assertEquals("the entry opens on the preset's name", listOf(ROOM), asks.map { it.start })
        asks.single().done(HALL)
        assertEquals("the store's taken answer toasts over the entry's title", listOf(RENAME to "name taken"), toasts)
        assertEquals("the entry asks again on the typed name", listOf(ROOM, HALL), asks.map { it.start })
    }

    @Test
    fun noEngineListsNothingAndRefusesEverySend() {
        val e = engine(null)
        e.imported(ROOM, AUTOEQ)
        assertEquals(listOf("import failed" to ROOM), toasts)
        assertTrue(e.pivots.value.isEmpty())
        val sends = runBlocking {
            listOf(
                e.on(SLOT, false), e.pick(SLOT, EqKind.Profile, EQ_CUSTOM), e.preamp(SLOT, PREAMP), e.band(SLOT, 0, EqField.Gain, PREAMP),
                e.add(SLOT, LOW_BAND), e.remove(SLOT), e.save(SLOT).outcome, e.resetCustom(SLOT), e.delete(SLOT, ROOM),
            )
        }
        assertEquals(List(sends.size) { EqOutcome.Refused }, sends)
    }

    @Test
    fun aNullReadToastsImportFailedAndSendsNothing() {
        val e = engine()
        e.import(SLOT)
        assertEquals(1, picks)
        e.imported(ROOM, null)
        assertEquals(listOf("import failed" to ROOM), toasts)
        assertTrue(fake.eq.view.value.presets.isEmpty())
    }

    @Test
    fun anImportToastsImportedOrImportFailedOverItsName() {
        val e = engine()
        e.imported(ROOM, AUTOEQ)
        e.imported(JUNK, "nothing here")
        assertEquals(listOf("imported" to ROOM, "import failed" to JUNK), toasts)
        assertEquals(listOf("no valid filters"), logs)
        assertEquals(listOf(ROOM), fake.eq.view.value.presets)
    }

    @Test
    fun aFullStoreAFailedWriteAndAGoneImportToastTheirAnswers() {
        engine(Told(fake.eq, EqResult(EqAnswer.NoSpace))).imported(ROOM, AUTOEQ)
        engine(Told(fake.eq, EqResult(EqAnswer.Failed, ROOM))).imported(TILT, AUTOEQ)
        val held = Held(fake.eq, Disconnected())
        held.gate.complete(Unit)
        engine(held).imported(TILT, AUTOEQ)
        assertEquals(listOf("too many presets" to "", "preset not saved" to ROOM, "preset not saved" to TILT), toasts)
        assertEquals(listOf("eq: player disconnected"), logs)
        assertTrue(fake.eq.view.value.presets.isEmpty())
    }

    private companion object {
        const val SLOT = "eq"
        const val ROOM = "Room One"
        const val JUNK = "Junk"
        const val TILT = "Tilt"
        const val HALL = "Hall"
        const val RENAME = "rename preset"
        const val OTHER = "Preamp: -2 dB\nFilter 1: ON PK Fc 2000 Hz Gain 1 dB Q 1.00"
        const val PRESET_1 = "Preset 1"
        const val AUTOEQ = "Preamp: -3 dB\nFilter 1: ON PK Fc 1000 Hz Gain 2 dB Q 1.41"
        const val GRAPHIC = "GraphicEQ: 20 0; 1000 -3"
        const val GONE = "gone"
        const val PREAMP = -20
        const val BANDS = 10
        const val RATE = 96_000
        const val CAPPED = 2
        const val NAME_MAX = 64
        val LOW = EqFilter(EqFilterType.LowShelf, 105_000, -15, 70)
        val LOW_BAND = EqBand(EqBandType.LowShelf, 105_000, 0, -15, 70)
    }
}
