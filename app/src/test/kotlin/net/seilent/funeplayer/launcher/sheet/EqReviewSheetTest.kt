package net.seilent.funeplayer.launcher.sheet

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import net.seilent.funekit.Nav
import net.seilent.funekit.Roles
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.api.engine.EQ_CUSTOM
import net.seilent.funekit.api.engine.EqCurve
import net.seilent.funekit.api.engine.EqFilter
import net.seilent.funekit.api.engine.EqFilterType
import net.seilent.funekit.api.engine.EqLevels
import net.seilent.funekit.api.engine.EqView
import net.seilent.funekit.api.engine.Crossfeed
import net.seilent.funekit.api.engine.Output
import net.seilent.funekit.api.engine.ReplayGain
import net.seilent.funekit.api.engine.Sound
import net.seilent.funekit.api.engine.Tube
import net.seilent.funekit.fake.FakeSet
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Accent
import net.seilent.funekit.kit.Covers
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.Menu
import net.seilent.funekit.kit.MenuForm
import net.seilent.funekit.kit.Scheme
import net.seilent.funekit.kit.Toast
import net.seilent.funekit.kit.ToastInk
import net.seilent.funekit.kit.ToastPlace
import net.seilent.funekit.kit.chrome
import net.seilent.funekit.kit.chromeOf
import net.seilent.funekit.kit.groundBands
import net.seilent.funekit.kit.menuInk
import net.seilent.funekit.kit.menuLayer
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.motion.Overlay
import net.seilent.funekit.kit.pageGround
import net.seilent.funekit.kit.roleStyle
import net.seilent.funekit.kit.toast
import net.seilent.funekit.kit.toastSurface
import net.seilent.funekit.kit.word
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.screens.eq.EqId
import net.seilent.funekit.screens.eq.EqKind
import net.seilent.funekit.screens.eq.EqModel
import net.seilent.funekit.screens.eq.EqRowsPane
import net.seilent.funekit.screens.eq.eqDraw
import net.seilent.funekit.screens.settings.HeaderLook
import net.seilent.funekit.screens.settings.SettingSheet
import net.seilent.funekit.screens.settings.SettingsId
import net.seilent.funekit.screens.settings.SettingsModel
import net.seilent.funekit.screens.settings.settingsChrome
import net.seilent.funekit.screens.settings.settingsDraw
import net.seilent.funekit.sheet.Dev
import net.seilent.funekit.sheet.Regions
import net.seilent.funekit.sheet.Render
import net.seilent.funekit.sheet.Sheet
import net.seilent.funekit.sheet.Tile
import net.seilent.funekit.sheet.toast
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.ui.eq.CORRECTION_HEADER
import net.seilent.funeplayer.ui.eq.EngineEq
import net.seilent.funeplayer.ui.settings.EFFECTS
import net.seilent.funeplayer.ui.settings.SettingKey
import net.seilent.funeplayer.ui.settings.SettingsInfo
import net.seilent.funeplayer.ui.settings.settingRows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class EqReviewSheetTest {
    private val render = Render(File("build/sheets"))
    private val unitDensity = Density(1f)
    private val fonts = createFontFamilyResolver(RuntimeEnvironment.getApplication())
    private val measurer = TextMeasurer(fonts, unitDensity, LayoutDirection.Ltr)
    private val covers = Covers(RuntimeEnvironment.getApplication().resources)
    private val r1 = Dev("480x800", "funeOS R1 board", 480, 800, listOf(Nav.None))
    private val a105 = Dev("720x1280", "funeOS A105 board", 720, 1280, listOf(Nav.None))
    private val boards = listOf(r1 to "r1", a105 to "a105")
    private val accent = Accent.color(Accent.defaultHue, true)
    private val fake = frozenFake(FakeSet.Main)

    init {
        Ink.scheme = Scheme.Dark
    }

    private class Scene(
        val kind: String,
        val note: String,
        val view: EqView,
        val refs: List<String> = emptyList(),
        val edit: String? = null,
        val sheet: ((EngineEq) -> SettingSheet)? = null,
        val correction: Boolean = false,
        val also: Scene? = null,
        val toast: Pair<String, String>? = null,
    )

    private val room = EqCurve(
        PREAMP,
        listOf(EqFilter(EqFilterType.LowShelf, LOW_HZ, LOW_GAIN, Q_WIDE), EqFilter(EqFilterType.Peak, KHZ, MID_GAIN, Q_MID), EqFilter(EqFilterType.HighShelf, HIGH_HZ, HIGH_GAIN, Q_WIDE)),
    )
    private val preset = EqView(key = ROOM, presets = listOf(PRESET_2, ROOM), shown = room)
    private val custom = EqView(key = EQ_CUSTOM, presets = listOf(ROOM), shown = EqCurve(CUSTOM_PREAMP, listOf(EqFilter(EqFilterType.Peak, KHZ, MID_GAIN, Q_FRESH))))
    private val capped = preset.copy(levels = EqLevels(level = CAPPED, rateHz = DSD_RATE, dsd = DSD_CLASS))
    private val dop = preset.copy(levels = EqLevels(dop = true, dopTrim = TRIM))
    private val long = EqView(key = LONG, presets = listOf(LONG), shown = room)
    private val ten = EqView(key = ROOM, presets = listOf(ROOM), shown = EqCurve(PREAMP, TEN_HZ.zip(TEN_GAIN) { hz, g -> EqFilter(EqFilterType.Peak, hz, g, Q_MID) }))
    private val many = EqView(key = PRESET_2, presets = (1..MANY).map { "$PRESET $it" }, shown = room)
    private val corrCurve = EqCurve(CORR_PREAMP, listOf(EqFilter(EqFilterType.Peak, KHZ, CORR_GAIN, Q_FRESH)))
    private val corr = EqView(key = EQ_CUSTOM, presets = listOf(ROOM), shown = corrCurve, levels = EqLevels(rateHz = RATE, peak10 = CORR_PEAK, preamp10 = CORR_PREAMP, corrected = true))
    private val headroom = EqView(
        key = EQ_CUSTOM, presets = listOf(ROOM), shown = EqCurve(USER_PREAMP, listOf(EqFilter(EqFilterType.Peak, KHZ, USER_GAIN, Q_FRESH))),
        levels = EqLevels(rateHz = RATE, peak10 = PAIR_PEAK, preamp10 = PAIR_PREAMP, alonePeak10 = CORR_PEAK, corrected = true),
    )
    private val corrCapped = corr.copy(levels = EqLevels(level = 1, rateHz = DSD_RATE, dsd = DSD_CLASS, peak10 = PAIR_PEAK, preamp10 = PAIR_PREAMP, alonePeak10 = CORR_PEAK, corrected = true))
    private val bass = EqCurve(STEP, listOf(EqFilter(EqFilterType.Peak, KHZ, CORR_GAIN, Q_FRESH)))
    private val update = EqView(key = EQ_CUSTOM, presets = listOf(BASS), shown = bass, origin = BASS)
    private val updateLong = EqView(key = EQ_CUSTOM, presets = listOf(WIDE), shown = bass, origin = WIDE)
    private val exported = EqView(key = BASS, presets = listOf(BASS), shown = bass)

    private fun ask(name: String): SettingSheet =
        SettingSheet(MenuForm.Dlg, "update preset?", listOf(name, "update preset", "keep preset"), lead = 1, mixedRow = 0, focus = 2, confirm = true, wrapLead = true)

    private fun pick(e: EngineEq): SettingSheet {
        val c = e.choices(SLOT, EqKind.Profile)
        val at = c.indexOfFirst { it.key == e.current(SLOT, EqKind.Profile) }
        return SettingSheet(MenuForm.Sheet, PROFILE, c.map { it.label }, mixed = c.map { '/' in it.key }, focus = maxOf(at, 0), mark = at, wrap = true, lift = true)
    }

    private val scenes = listOf(
        Scene("eq-off", "EQ on, PROFILE off: EQ, PROFILE and IMPORT", EqView()),
        Scene("eq-preset", "a preset shown: DELETE PRESET, RENAME PRESET, EXPORT PRESET, IMPORT, PREAMP, PEAK GAIN with no value before its scan, three bands, ADD BAND, REMOVE BAND", preset, listOf("eq-500")),
        Scene("eq-custom", "custom: SAVE PRESET, RESET CUSTOM, IMPORT, one band", custom, listOf("eq-500-custom")),
        Scene("eq-missing", "a preset whose file is gone: PROFILE reads `Room One (missing)` and no bands list", EqView(key = ROOM, presets = listOf(PRESET_2), missing = true)),
        Scene("eq-capped", "the output capped at level 2, funeOS's DSD cap state: TOTAL `eq off at` the cap and PEAK GAIN `0.0 db` after PREAMP", capped, listOf("eq-500-headroom-dsd")),
        Scene("eq-dop", "DoP playing with trim 1: TOTAL `eq off for dop` and PEAK GAIN from the trim", dop, listOf("eq-500-headroom-dop")),
        Scene("eq-profile-pick", "the PROFILE sheet: off, the presets in order, custom, the mark on the shown preset", preset, listOf("eq-500-pick"), sheet = ::pick),
        Scene("eq-band", "band 1 in its edit look", preset, listOf("eq-500-band", "eq-500-edit"), edit = "eq:Band:0"),
        Scene("eq-preamp-adjust", "PREAMP in its edit look on a capped output", capped, listOf("eq-500-peak"), edit = "eq:Preamp"),
        Scene("eq-delete", "DELETE PRESET asks `delete preset?` with `delete preset` and `keep preset`", preset, listOf("eq-500-delete"), sheet = { DELETE_SHEET }),
        Scene("eq-reset", "RESET CUSTOM asks `reset custom?` with `reset custom` and `keep custom`", custom, listOf("eq-500-resetconfirm"), sheet = { RESET_SHEET }),
        Scene("eq-long-name", "a 64 byte preset name on PROFILE and in its sheet", long, sheet = ::pick),
        Scene("eq-ten-bands", "ten bands: no ADD BAND, REMOVE BAND the last row, the list past the board's bottom", ten),
        Scene("eq-profile-many", "the PROFILE sheet with 14 presets, longer than the board", many, sheet = ::pick),
        Scene(
            "eq-correction", "the correction eq page at its top: custom -4.0 db with band 1 +3.0 db, TOTAL the correction's own preamp as it plays alone",
            corr, listOf("eq-500-correction-top", "eq-500-correction"), correction = true,
        ),
        Scene("eq-correction-dop", "the correction eq page under DoP: TOTAL `eq off for dop` and PEAK GAIN from the trim", corr.copy(levels = corr.levels.copy(dop = true, dopTrim = TRIM)), listOf("eq-500-correction-dop"), correction = true),
        Scene("eq-headroom", "both stages playing, the eq page: TOTAL the pair's preamp -6.0 db, PEAK GAIN the pair's -1.0 db", headroom, listOf("eq-500-headroom")),
        Scene(
            "eq-correction-capped", "the output at level 1, the correction rows alone playing: the correction page reads its own preamp and the alone peak", corrCapped, correction = true,
            also = Scene("eq-correction-capped-user", "the eq page at level 1: TOTAL `eq off at` the cap", headroom.copy(levels = corrCapped.levels)),
        ),
        Scene("eq-update", "custom from Bass one preamp step down: UPDATE PRESET reads Bass after SAVE PRESET", update, listOf("eq-500-update")),
        Scene("eq-update-confirm", "UPDATE PRESET asks `update preset?` over the name, `keep preset` focused", update, listOf("eq-500-updateconfirm"), sheet = { ask(BASS) }),
        Scene("eq-update-long", "the update ask with a 64 byte name, its lead in two lines", updateLong, listOf("eq-500-updatelong"), sheet = { ask(WIDE) }),
        Scene("eq-export", "a preset shown: EXPORT PRESET after DELETE PRESET and RENAME PRESET, and the `exported` toast over the written name", exported, listOf("eq-500-export"), toast = "exported" to BASS),
    )

    private fun DrawScope.menuOver(sheet: SettingSheet, s: Scale, dev: Dev) {
        val menu = Menu()
        menu.open(sheet.form, sheet.title, sheet.items, 0L, sheet.readOnly, sheet.mixedRow, lead = sheet.lead, confirm = sheet.confirm)
        if (sheet.focus >= 0) menu.value(sheet.focus, sheet.mark, sheet.wrap, 0L)
        if (sheet.values.isNotEmpty() || sheet.mixed.isNotEmpty()) menu.cells(sheet.values, sheet.mixed, -1)
        if (sheet.wrapLead) menu.wrapLead()
        menu.frame(px(Tok.statusTop + Tok.statusHeight, s.stdPpu), dev.h)
        val ink = menuInk(measurer, fonts, menu, s, unitDensity, true, covers)
        val plan = menu.plan(ink)
        menu.settle(plan)
        val o = Overlay(if (sheet.form == MenuForm.Sheet) OverKind.Sheet else OverKind.Dlg).also { it.open(0L) }
        menuLayer(menu, ink, plan, o, s, NOW, accent, true, Paint())
    }

    private fun shot(dev: Dev, board: String, sc: Scene): Triple<Bitmap, Scale, Regions> {
        val s = scale(dev.window(Nav.None), Nav.None, Surface.Page)
        val header = if (sc.correction) CORRECTION_HEADER else EQ
        val rows = EngineEq(sc.correction, { fake.eq }, mutableStateOf(sc.view), {}, {}, { _, _ -> }, { _, _ -> }, {}) { false }
        val pane = EqRowsPane(header, rows)
        val m = EqModel(1L, EqId(header))
        val d = eqDraw(m, s, measurer, fonts, unitDensity, covers, accent, true) { pane }
        m.pivots = pane.pivots.value
        sc.edit?.let { k ->
            val i = m.rows(0).indexOfFirst { it.key == k }
            m.down(i, 0L)
            m.cancel(0L)
            m.edit(m.rows(0)[i].key, false)
        }
        val c = settingsChrome(chromeOf(measurer, fonts, s, unitDensity, header, m.names, covers, Roles.settingsItem.case, Roles.settingsItem.weight), HeaderLook.Page).also { it.select(0) }
        val rec = Regions(board, dev.w, dev.h, s)
        val sheet = sc.sheet?.invoke(rows)
        val shown = sc.toast?.let { (a, b) -> Toast().also { it.show(0L, a, b) } }
        val img = ImageBitmap(dev.w, dev.h)
        CanvasDrawScope().draw(unitDensity, LayoutDirection.Ltr, Canvas(img), Size(dev.w.toFloat(), dev.h.toFloat())) {
            drawRect(Ink.bg)
            pageGround(groundBands(dev.h, true), accent)
            with(d) { content(m.pivot, m.pane(m.pivot).px, rec, header) { i -> d.look(m.pivot, i, NOW) } }
            chrome(c, NOW)
            rec.chrome("chrome", c, NOW, dev.w)
            if (sheet != null) menuOver(sheet, s, dev)
            if (shown != null) {
                val ink = ToastInk(
                    measurer.word(shown.artist, Roles.toastArtist, roleStyle(Roles.toastArtist, s, unitDensity, Ink.white), fonts, unitDensity, null, s.board.fontHanMinPx),
                    measurer.word(shown.title, Roles.toastTitle, roleStyle(Roles.toastTitle, s, unitDensity, Ink.white), fonts, unitDensity, null, s.board.fontHanMinPx),
                )
                shown.frame(ToastPlace.Bottom, toastSurface(s, s.navOn), 0L)
                shown.frame(ToastPlace.Bottom, toastSurface(s, s.navOn), TOAST_AT)
                toast(shown, ink, s, TOAST_AT)
                rec.toast("toast", shown, ink, s, TOAST_AT, dev.w)
            }
        }
        return Triple(img.asAndroidBitmap(), s, rec)
    }

    private fun tile(dev: Dev, board: String, sc: Scene): Tile {
        val (bmp, s, rec) = shot(dev, board, sc)
        return render.tile(FOLDER, "$board-${sc.kind}", "funeplayer ${dev.label}", listOf(render.facts(dev, Nav.None, s), sc.note), bmp, emptyList(), s.stdPpu, rec)
    }

    private fun funeOs(dev: Dev, board: String, kind: String): Tile? {
        val root = System.getenv(REF_ENV) ?: return null
        val f = File(root, "$board/$kind.png").takeIf { it.exists() } ?: return null
        val bmp = BitmapFactory.decodeFile(f.path) ?: return null
        return render.tile(FOLDER, "funeos-$board-$kind", "funeOS ${dev.label}", listOf("funeOS shot `$board/$kind`, ACCENT ON at hue ${Accent.defaultHue}, its own rows and its MODE row"), bmp, emptyList(), dev.stdPpu)
    }

    private fun settingsTile(dev: Dev, board: String, eq: String): Tile {
        val s = scale(dev.window(Nav.None), Nav.None, Surface.Page)
        val m = SettingsModel(0L, SettingsId(SETTINGS)).also { it.pivots = settingRows(SettingsInfo(sound = SOUND, eq = eq)) }
        val d = settingsDraw(m, s, measurer, fonts, unitDensity, covers, accent, true)
        val pv = m.names.indexOf(EFFECTS)
        m.pivot = pv
        val rows = m.rows(pv)
        m.pane(pv).focus.set(rows.indexOfFirst { it.key == SettingKey.Eq.name }.coerceAtLeast(0), rows.size, 0L, false)
        val c = settingsChrome(chromeOf(measurer, fonts, s, unitDensity, SETTINGS, m.names, covers), HeaderLook.Settings).also { it.select(pv) }
        val img = ImageBitmap(dev.w, dev.h)
        CanvasDrawScope().draw(unitDensity, LayoutDirection.Ltr, Canvas(img), Size(dev.w.toFloat(), dev.h.toFloat())) {
            drawRect(Ink.bg)
            pageGround(groundBands(dev.h, true), accent)
            with(d) { content(pv, 0) { r -> m.look(pv, r, NOW) } }
            chrome(c, NOW)
        }
        return render.tile(FOLDER, "$board-eq-long-name-settings", "funeplayer ${dev.label}, settings", listOf(render.facts(dev, Nav.None, s), "the settings EQ row with the 64 byte name"), img.asAndroidBitmap(), emptyList(), s.stdPpu)
    }

    @Test
    fun eqReviewSheets() {
        for (sc in scenes) {
            val tiles = boards.flatMap { (dev, board) -> listOf(tile(dev, board, sc)) + sc.refs.mapNotNull { funeOs(dev, board, it) } }
            val long = if (sc.kind == "eq-long-name") boards.map { (dev, board) -> settingsTile(dev, board, LONG) } else emptyList()
            val extra = long + (sc.also?.let { a -> boards.map { (dev, board) -> tile(dev, board, a) } } ?: emptyList())
            render.write(Sheet(FOLDER, sc.kind, listOf("EQ page: ${sc.note}. funeplayer at its ACCENT OFF default, beside the nearest funeOS shots when the run has the references."), tiles + extra))
        }
        render.index(FOLDER, listOf(
            "# EQ page, funeplayer's", "",
            "- look: one pivot with no name (`FB-eq-pivot`): one set plays on every output, so the page names no headphones or bluetooth",
            "- look: IMPORT opens Android's document picker (`FB-eq-import`); a refused import toasts `import failed` over the file's name and its parser lines go to the log, no sheet; nothing shows from the picker closing to the toast, where funeOS marks the file `importing` while a GraphicEQ fit runs",
            "- `eq-off.png`, `eq-preset.png`, `eq-custom.png`, `eq-missing.png`: PROFILE reads `off`, the preset, `custom` or `<name> (missing)`; a preset adds DELETE PRESET, RENAME PRESET and EXPORT PRESET, custom SAVE PRESET and RESET CUSTOM",
            "- `eq-capped.png`, `eq-dop.png`: TOTAL `eq off at <cap>` with PEAK GAIN `0.0 db`, or `eq off for dop` with PEAK GAIN from the trim",
            "- `eq-profile-pick.png`, `eq-delete.png`, `eq-reset.png`: the `profile` sheet, the `delete preset?` and `reset custom?` dialogs",
            "- `eq-band.png`, `eq-preamp-adjust.png`: the row's edit look only; the band field sheet and the adjust HUD with its peak line draw in the host overlay, which these tiles do not hold, so their look needs the device",
            "- `eq-long-name.png`: a 64 byte name on PROFILE, in its sheet and on the settings EQ row",
            "- `eq-ten-bands.png`, `eq-profile-many.png`: the longest page (ten bands, REMOVE BAND last) and a PROFILE sheet of 14 presets",
            "- `eq-correction.png`, `eq-correction-dop.png`, `eq-headroom.png`, `eq-correction-capped.png`: the correction eq page alone, under DoP, both stages with TOTAL on the eq page, and level 1 on each page",
            "- `eq-update.png`, `eq-update-confirm.png`, `eq-update-long.png`: UPDATE PRESET with the origin's name, its ask, and the ask with a 64 byte name in two lead lines",
            "- look: `eq-export.png`: EXPORT PRESET opens Android's create document picker (`FB-eq-export`); a written document toasts `exported` over its name, a failed write `card not available`",
            "- funeOS beside: `eq-500` (`eq-preset`), `eq-500-custom` (`eq-custom`), `eq-500-pick` (`eq-profile-pick`), `eq-500-band` and `eq-500-edit` (`eq-band`), `eq-500-delete` (`eq-delete`), `eq-500-resetconfirm` (`eq-reset`), `eq-500-headroom-dsd` (`eq-capped`), `eq-500-headroom-dop` (`eq-dop`, R1 only), `eq-500-peak` (`eq-preamp-adjust`), `eq-500-correction-top` and `eq-500-correction` (`eq-correction`, the second with its knob focus six rows down), `eq-500-correction-dop` (`eq-correction-dop`), `eq-500-headroom` (`eq-headroom`), `eq-500-update`, `eq-500-updateconfirm` and `eq-500-updatelong` (the update kinds; funeOS's long one is the page with no ask), `eq-500-export` (`eq-export`), when the run has `$REF_ENV` (ACCENT ON at hue ${Accent.defaultHue}); each holds the MODE row, which this one mode page has not, so no tile pairs",
            "- tiles: R1 and A105; regions on funeplayer's tiles, none pairs",
        ))
    }

    private companion object {
        const val FOLDER = "eq"
        const val EQ = "eq"
        const val SLOT = "eq"
        const val SETTINGS = "settings"
        const val PROFILE = "profile"
        const val REF_ENV = "FUNEOS_REF"
        const val ROOM = "Room One"
        const val PRESET_2 = "Preset 2"
        const val LONG = "Room One Studio Mix Room One Studio Mix Room One Studio Mix Room"
        const val PREAMP = -30
        const val CUSTOM_PREAMP = -20
        const val LOW_HZ = 105_000
        const val KHZ = 1_000_000
        const val HIGH_HZ = 8_000_000
        const val LOW_GAIN = 64
        const val MID_GAIN = -24
        const val HIGH_GAIN = -15
        const val Q_WIDE = 70
        const val Q_MID = 141
        const val Q_FRESH = 140
        const val CAPPED = 2
        const val DSD_RATE = 352_800
        const val DSD_CLASS = 3
        const val TRIM = 1
        const val PRESET = "Preset"
        const val MANY = 14
        const val NOW = 1000L
        const val TOAST_AT = 500L
        const val CORR_PREAMP = -40
        const val CORR_GAIN = 30
        const val CORR_PEAK = -10
        const val USER_PREAMP = -20
        const val USER_GAIN = 20
        const val PAIR_PREAMP = -60
        const val PAIR_PEAK = -10
        const val RATE = 44_100
        const val STEP = -1
        const val BASS = "Bass"
        const val WIDE = "WWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWWW"
        val TEN_HZ = listOf(31_000, 62_000, 125_000, 250_000, 500_000, 1_000_000, 2_000_000, 4_000_000, 8_000_000, 16_000_000)
        val TEN_GAIN = listOf(40, 30, 20, 10, 0, -10, -20, -30, -40, -50)
        val SOUND = Sound(false, 0, ReplayGain.Off, 0f, Crossfeed.Off, 100, Tube.Off, Output.System, null, null, null)
        val DELETE_SHEET = SettingSheet(MenuForm.Dlg, "delete preset?", listOf("delete preset", "keep preset"), focus = 1, confirm = true)
        val RESET_SHEET = SettingSheet(MenuForm.Dlg, "reset custom?", listOf("reset custom", "keep custom"), focus = 1, confirm = true)
    }
}
