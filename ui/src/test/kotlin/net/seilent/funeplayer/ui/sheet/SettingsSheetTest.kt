package net.seilent.funeplayer.ui.sheet

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import net.seilent.funekit.Nav
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Accent
import net.seilent.funekit.kit.Band
import net.seilent.funekit.kit.Covers
import net.seilent.funekit.kit.Menu
import net.seilent.funekit.kit.MenuForm
import net.seilent.funekit.kit.SettingInk
import net.seilent.funekit.kit.SettingMeasure
import net.seilent.funekit.kit.ThumbFade
import net.seilent.funekit.kit.chrome
import net.seilent.funekit.kit.chromeOf
import net.seilent.funekit.kit.groundBands
import net.seilent.funekit.kit.menuInk
import net.seilent.funekit.kit.menuLayer
import net.seilent.funekit.kit.motion.Curves
import net.seilent.funekit.kit.motion.OverKind
import net.seilent.funekit.kit.motion.Overlay
import net.seilent.funekit.kit.motion.PivotMotion
import net.seilent.funekit.kit.pageGround
import net.seilent.funekit.kit.penPx
import net.seilent.funekit.kit.settingInk
import net.seilent.funekit.kit.settingMeasure
import net.seilent.funekit.kit.settingSub
import net.seilent.funekit.kit.settingTitle
import net.seilent.funekit.kit.settingValue
import net.seilent.funekit.kit.stack.layer
import net.seilent.funekit.kit.thumb
import net.seilent.funekit.kit.thumbOf
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.sheet.Dev
import net.seilent.funekit.sheet.Regions
import net.seilent.funekit.sheet.Render
import net.seilent.funekit.sheet.Sheet
import net.seilent.funekit.sheet.menuLayer
import net.seilent.funekit.api.engine.Crossfeed
import net.seilent.funekit.api.engine.Output
import net.seilent.funekit.api.engine.Outputs
import net.seilent.funekit.api.engine.ReplayGain
import net.seilent.funekit.api.engine.Sound
import net.seilent.funekit.api.engine.Tube
import net.seilent.funekit.screens.settings.HeaderLook
import net.seilent.funekit.screens.settings.SettingRow
import net.seilent.funekit.screens.settings.settingsChrome
import net.seilent.funekit.screens.settings.settingsLift
import net.seilent.funekit.screens.settings.valueSheet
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
import kotlin.math.roundToInt
import net.seilent.funekit.kit.Ink as KitInk

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class SettingsSheetTest {
    private val render = Render(File("build/sheets"))
    private val unitDensity = Density(1f)
    private val fonts = createFontFamilyResolver(RuntimeEnvironment.getApplication())
    private val measurer = TextMeasurer(fonts, unitDensity, LayoutDirection.Ltr)
    private val covers = Covers(RuntimeEnvironment.getApplication().resources)
    private val r1 = Dev("480x800", "funeOS R1 board", 480, 800, listOf(Nav.None, Nav.Buttons))
    private val a105 = Dev("720x1280", "funeOS A105 board", 720, 1280, listOf(Nav.None, Nav.Buttons))
    private val boardOf = mapOf(r1 to "r1", a105 to "a105")
    private val accent = Accent.forHue(Accent.defaultHue)

    private class Row(val title: String, val value: String, val words: List<String>, val sub: String?, val editable: Boolean, val tall: Boolean = false)

    private class Pane(val rows: List<SettingInk>, val top: Int, val bottom: Int) {
        val tops: List<Int> = rows.runningFold(0) { y, r -> y + r.size.px }.dropLast(1)
        val heights: List<Int> = rows.map { it.size.px }
        val content: Int = heights.sum()
        val view: Int = bottom - top
        val limit: Int = if (content - view <= 1) 0 else content - view

        fun want(focus: Int, off: Int): Int {
            val t = tops[focus]
            val h = heights[focus]
            val w = if (t < off) t else if (t + h > off + view) t + h - view else off
            return w.coerceIn(0, limit)
        }
    }

    private class Spot(val pivot: Int, val focus: Int, val off: Int)

    private class Anim(val t0: Long, val from: Int, val to: Int) {
        val end: Long = t0 + Tok.motion_scroll.toLong()

        fun at(t: Long): Int {
            if (t >= end) return to
            val k = ((t - t0).toFloat() / Tok.motion_scroll).coerceIn(0f, 1f)
            return (from + (to - from) * Curves.easeIn.at(k)).roundToInt()
        }
    }

    private class Run(val panes: List<Pane>, start: Spot) {
        var pivot = start.pivot
        var focus = start.focus
        private var anim: Anim? = null
        private var rest = start.off
        val fade = ThumbFade()

        fun off(t: Long): Int = anim?.at(t) ?: rest

        fun moving(t: Long): Boolean = anim?.let { t >= it.t0 && t < it.end } == true

        fun target(): Int = anim?.to ?: rest

        fun scrollTo(t: Long, want: Int) {
            if (want == target()) return
            anim = Anim(t, off(t), want)
        }

        fun lift(t: Long, by: Int) {
            anim = Anim(t, off(t), target() + by)
        }

        fun knob(t: Long) {
            val p = panes[pivot]
            val next = (focus + 1).coerceAtMost(p.rows.lastIndex)
            if (next == focus) return
            focus = next
            scrollTo(t, p.want(focus, target()))
        }

        fun showPivot(p: Int, t: Long) {
            pivot = p
            focus = 0
            anim = null
            rest = 0
            fade.show(t)
        }

        fun focusOn(p: Int, row: Int, t: Long) {
            if (p != pivot) showPivot(p, t)
            focus = row
            scrollTo(t, panes[pivot].want(focus, target()))
        }

        fun on(): Boolean = panes[pivot].limit > 0
    }

    private class Kind(
        val name: String,
        val note: String,
        val nav: Nav = Nav.None,
        val end: Long,
        val acts: List<Pair<Long, (Run, Long) -> Unit>> = emptyList(),
        val switchTo: Int = -1,
        val sheet: Int = -1,
        val scanning: Boolean = false,
        val notRead: Int = 0,
        val edit: SettingKey? = null,
        val steps: List<Int> = emptyList(),
        val rate: Int = 0,
        val r1Only: Boolean = false,
        val nout: Boolean = false,
    )

    private fun edit(name: String, key: SettingKey, turns: Int, note: String, r1Only: Boolean = false): Kind {
        val steps = if (turns > 0) List(turns) { -1 } else listOf(1)
        val end = AT + SELECT_GAP + EDIT_GAP + (if (turns > 0) turns * KNOB else 0) + SHOT
        return Kind(name, note, end = end, edit = key, steps = steps, r1Only = r1Only)
    }

    private val editKinds = listOf(
        edit("settings-500-editkey-crossfeed", SettingKey.Crossfeed, 0, "effects, the CROSSFEED value sheet, one knob step down onto DEFAULT, the mark on OFF"),
        edit("settings-500-editkey-crossfeed-1", SettingKey.Crossfeed, 1, "CROSSFEED, one knob step up, wrapping onto JAN MEIER"),
        edit("settings-500-editkey-crossfeed-2", SettingKey.Crossfeed, 2, "CROSSFEED, two knob steps up onto CHU MOY"),
        edit("settings-500-editkey-crossfeed-3", SettingKey.Crossfeed, 3, "CROSSFEED, three knob steps up onto DEFAULT"),
        edit("settings-500-editkey-tube", SettingKey.Tube, 0, "effects, the TUBE value sheet, one knob step down onto LOW"),
        edit("settings-500-editkey-tube-1", SettingKey.Tube, 1, "TUBE, one knob step up, wrapping onto HIGH"),
        edit("settings-500-editkey-tube-2", SettingKey.Tube, 2, "TUBE, two knob steps up onto MID"),
        edit("settings-500-editkey-tube-3", SettingKey.Tube, 3, "TUBE, three knob steps up onto LOW"),
        edit("settings-500-editkey-width", SettingKey.Width, 0, "effects, the STEREO WIDTH value sheet, one knob step down onto 50%"),
        edit("settings-500-editkey-width-1", SettingKey.Width, 1, "STEREO WIDTH, one knob step up, wrapping onto 200%"),
        edit("settings-500-editkey-replaygain", SettingKey.ReplayGain, 0, "effects, the REPLAYGAIN value sheet, one knob step down onto TRACK"),
        edit("settings-500-editkey-replaygain-1", SettingKey.ReplayGain, 1, "REPLAYGAIN, one knob step up, wrapping onto ALBUM"),
        edit("settings-500-editkey-replaygain-2", SettingKey.ReplayGain, 2, "REPLAYGAIN, two knob steps up onto TRACK"),
        edit("settings-500-editkey-crossfade-2", SettingKey.XFade, 2, "effects, the CROSSFADE step sheet high to low, two knob steps up from OFF onto 2 S, applied live to the row"),
        edit("settings-500-editkey-crossfade-4", SettingKey.XFade, 4, "CROSSFADE, four knob steps up onto 5 S, applied live to the row"),
        edit("settings-500-editkey-dsdoutput", SettingKey.DsdOutput, 0, "output, the DSD OUTPUT value sheet, one knob step down onto PCM", r1Only = true),
        Kind("settings-500-rate-44100-pcm", "output, SAMPLE RATE focused while 44100 Hz PCM plays", end = AT + FOCUS_GAP + SHOT, rate = RATE_44, r1Only = true),
        Kind("settings-500-rate-384000-pcm", "output, SAMPLE RATE focused while 384000 Hz PCM plays", end = AT + FOCUS_GAP + SHOT, rate = RATE_384, r1Only = true),
        Kind("settings-500-focus-samplerate-nooutput", "output, SAMPLE RATE focused while the output is down, NO AUDIO OUTPUT", end = AT + FOCUS_GAP + SHOT, nout = true),
    )

    private val editPivot = mapOf(SettingKey.DsdOutput to OUTPUT)

    private fun editRow(key: SettingKey): SettingRow =
        settingRows(SettingsInfo(sound = SOUND, outputs = Outputs(dop = true))).flatMap { it.rows }.first { it.key == key.name }

    private fun liveValue(k: Kind): String? {
        val key = k.edit ?: return null
        if (key != SettingKey.XFade) return null
        val sh = valueSheet(editRow(key))
        val n = sh.items.size
        return sh.items[((sh.focus + k.steps.sum()) % n + n) % n]
    }

    private fun knobs(n: Int): List<Pair<Long, (Run, Long) -> Unit>> = (0 until n).map { i -> AT + i * KNOB to { r: Run, t: Long -> r.knob(t) } }

    private fun focusAt(p: Int, row: Int): List<Pair<Long, (Run, Long) -> Unit>> = listOf(AT to { r: Run, t: Long -> r.focusOn(p, row, t) })

    private val kinds = listOf(
        Kind("settings-500", "output, the first row focused", end = AT + SHOT),
        Kind("settings-500-8", "output after 8 knob steps: the focus clamps on SAMPLE RATE, the list at its end, the thumb shown", end = AT + 8 * KNOB + SHOT, acts = knobs(8)),
        Kind("settings-500-bottom", "output after 30 knob steps: the thumb faded", end = AT + 30 * KNOB + SHOT, acts = knobs(30)),
        Kind("settings-500-folders", "library, LIBRARY FOLDERS focused, the library folders sheet 500 ms in", end = AT + SELECT_GAP + SHOT, acts = focusAt(LIBRARY, 0), sheet = FOLDERS),
        Kind("settings-500-about", "system, ABOUT focused, the about sheet 500 ms in", end = AT + SELECT_GAP + SHOT, acts = focusAt(SYSTEM, ABOUT_ROW), sheet = ABOUT),
        Kind("settings-500-scanning", "library, RESCAN LIBRARY focused while a scan runs", end = AT + FOCUS_GAP + SHOT, acts = focusAt(LIBRARY, 1), scanning = true),
        Kind("settings-500-notread", "library, RESCAN LIBRARY focused after a scan left 3 not read", end = AT + FOCUS_GAP + SHOT, acts = focusAt(LIBRARY, 1), notRead = 3),
        Kind("settings-500-notread-50000", "library, RESCAN LIBRARY focused after a scan left 50000 not read", end = AT + FOCUS_GAP + SHOT, acts = focusAt(LIBRARY, 1), notRead = 50000),
        Kind("settings-500-notread-3-blur", "library, LIBRARY FOLDERS focused after a scan left 3 not read", end = AT + FOCUS_GAP + SHOT, acts = focusAt(LIBRARY, 0), notRead = 3),
        Kind("settings-1200-pivot-library", "library after the T5 from output, at rest", end = AT + PIVOT_REST, switchTo = LIBRARY),
        Kind("settings-1200-pivot-system", "system after the T5 from output, at rest", end = AT + PIVOT_REST, switchTo = SYSTEM),
        Kind(T5_SHOT, "the T5 from output to effects 150 ms in", end = AT + PIVOT_OUT_SHOT, switchTo = EFFECTS),
        Kind("settings-450-pivot-effects", "the T5 from output to effects 450 ms in", end = AT + PIVOT_IN_SHOT, switchTo = EFFECTS),
        Kind("settings-500-focus-resume", "library, RESUME focused", end = AT + FOCUS_GAP + SHOT, acts = focusAt(LIBRARY, RESUME_ROW)),
        Kind("settings-500-focus-scrobble", "system, SCROBBLE focused", end = AT + FOCUS_GAP + SHOT, acts = focusAt(SYSTEM, SCROBBLE_ROW)),
        Kind("navbar-settings", "NAV BAR ON, output, the first row focused", nav = Nav.Buttons, end = AT + SHOT),
        Kind("navbar-settings-end", "NAV BAR ON, output after 30 knob steps", nav = Nav.Buttons, end = AT + 30 * KNOB + SHOT, acts = knobs(30)),
    )

    private fun output(dev: Dev, rate: Int = 0, nout: Boolean = false): List<Row> {
        val out = mutableListOf(
            Row("priority", "jack", listOf("newest", "jack", "bluetooth"), "jack or headset when both connect", true),
            Row("volume step", "5%", listOf("10%", "5%", "2%"), null, true),
            Row("max volume", "100", MAX_VOLUME.reversed(), null, true),
            Row("power on volume", "last", POWER_ON.reversed(), null, true),
            Row("balance", "center", emptyList(), null, true),
        )
        if (dev === r1) out += Row("gain", "low", listOf("high", "mid", "low"), "jack level: high 2 V, mid 1 V, low 0.5 V", true)
        out += Row("digital filter", "fast", if (dev === r1) R1_FILTERS else A105_FILTERS, null, true)
        if (dev === r1) out += Row("dsd output", "dop", listOf("dop", "pcm"), "DoP skips EQ, crossfeed, tube, width", true)
        out += Row("sample rate", if (nout) "no audio output" else if (rate > 0) "auto $rate" else "auto", emptyList(), null, false)
        return out
    }

    private fun effects(crossfade: String?) = listOf(
        Row("correction eq", "off", emptyList(), "headphone correction before EQ", false, tall = true),
        Row("eq", "off", emptyList(), null, false),
        Row("crossfeed", "off", listOf("off", "default", "chu moy", "jan meier"), "blends left and right on the jack", true),
        Row("tube", "off", listOf("off", "low", "mid", "high"), "adds tube harmonics on the jack", true),
        Row("stereo width", "off", listOf("off", "50%", "75%", "125%", "150%", "200%"), "widens or narrows stereo on the jack", true),
        Row("replaygain", "off", listOf("off", "track", "album"), "plays at the ReplayGain tag level", true),
        Row("crossfade", crossfade ?: "off", listOf("5 s", "3 s", "2 s", "1 s", "off"), null, true),
    )

    private fun library(scanning: Boolean, notRead: Int) = listOf(
        Row("library folders", "", emptyList(), null, false),
        Row("rescan library", if (scanning) "scanning" else if (notRead > 0) "$notRead not read" else "$SONGS songs", listOfNotNull("scanning", "$notRead not read".takeIf { notRead > 0 }), null, false),
        Row("play through", "off", listOf("off", "folders", "albums", "playlist", "library"), "what plays when the queue ends", true),
        Row("resume", "position", listOf("off", "track", "position"), "restores the queue at power on", true),
    )

    private val system = listOf(
        Row("export settings", "", emptyList(), null, false),
        Row("date/time", "2026-10-11 13:51", emptyList(), null, false),
        Row("phone app", "off", listOf("off", "on"), "keeps Bluetooth on for funeCOMP", true),
        Row("scrobble", "card log", listOf("phone", "card log", "off"), "logs plays to the phone or card", true),
        Row("about", "shot", emptyList(), null, false),
    )

    private fun panes(dev: Dev, s: Scale, meas: SettingMeasure, scanning: Boolean, k: Kind? = null): List<Pane> {
        val top = px(s.board.page_contentTop, s.ppu)
        val bottom = px(s.stdContentBottom, s.stdPpu)
        fun pane(rows: List<Row>) = Pane(rows.map { settingInk(measurer, fonts, unitDensity, covers, meas, it.title, it.value, it.words, it.sub, it.editable, it.tall) }, top, bottom)
        val empty = Pane(emptyList(), top, bottom)
        return listOf(pane(output(dev, k?.rate ?: 0, k?.nout == true)), pane(effects(k?.let(::liveValue))), pane(library(scanning, k?.notRead ?: 0)), empty, empty, empty, empty, pane(system))
    }

    private fun DrawScope.row(ink: SettingInk, focused: Boolean, rec: Regions, name: String, edit: Boolean = false) {
        val title = if (focused) Tok.type_settingsItem_alpha else Tok.type_settingsItem_alphaDim
        val value = if (edit) Tok.alpha_full else if (focused) Tok.settingsValueFocused else Tok.settingsValueDim
        val valueInk = if (edit) accent else KitInk.white
        val sub = if (focused) Tok.type_settingsSub_alpha else Tok.type_settingsSub_alphaDim
        settingValue(ink, value, valueInk)
        settingSub(ink, sub)
        settingTitle(ink, title)
        for (j in ink.value.indices) rec.word("$name.value$j", ink.value[j], penPx(ink.valueX64[j]), ink.valueBase[j].toFloat(), value, valueInk)
        val w = ink.sub
        if (w != null) {
            rec.clip(0f, 0f, ink.right.toFloat(), ink.size.px.toFloat()) {
                rec.word("$name.sub", w, penPx(ink.titleX64), ink.subBase.toFloat(), sub, KitInk.white)
            }
        }
        val c = ink.glowClip
        rec.clip(c.x0.toFloat(), c.y0.toFloat(), c.x1.toFloat(), c.y1.toFloat()) {
            for (j in ink.title.indices) rec.word("$name.title$j", ink.title[j], penPx(ink.titleX64), ink.titleBase[j].toFloat(), title, KitInk.white)
        }
    }

    private fun DrawScope.pane(p: Pane, off: Int, focus: Int, rec: Regions, name: String, edit: Int = -1) {
        clipRect(0f, p.top.toFloat(), size.width, p.bottom.toFloat()) {
            rec.clip(0f, p.top.toFloat(), size.width, p.bottom.toFloat()) {
                for (i in p.rows.indices) {
                    val y = p.top + p.tops[i] - off
                    if (y + p.heights[i] <= p.top || y >= p.bottom) continue
                    translate(0f, y.toFloat()) {
                        rec.move(0f, y.toFloat()) { row(p.rows[i], i == focus, rec, "$name.row$i", i == edit) }
                    }
                }
            }
        }
    }

    private fun DrawScope.thumbOfPane(s: Scale, p: Pane, off: Int, fade: Float, rec: Regions, bands: List<Band>) {
        if (fade <= 0f) return
        val r = thumbOf(s, p.top, p.bottom, p.view.toLong(), p.content.toLong(), off.toLong()) ?: return
        thumb(r, fade)
        rec.thumbParts("page.thumb", r, Tok.scrollbar_alpha * fade, bands, accent)
    }

    private fun sheetOf(k: Kind, s: Scale, h: Int): Menu {
        val m = Menu()
        val key = k.edit
        if (key != null) {
            val sh = valueSheet(editRow(key))
            m.open(sh.form, sh.title, sh.items, AT + SELECT_GAP, sh.readOnly, sh.mixedRow, lead = sh.lead)
            m.value(sh.focus, sh.mark, sh.wrap, AT + SELECT_GAP)
            k.steps.forEachIndexed { i, d -> m.step(d, AT + SELECT_GAP + EDIT_GAP + i * KNOB) }
        } else if (k.sheet == FOLDERS) {
            m.open(MenuForm.Sheet, "library folders", listOf(ROOT, DOT_RULE), AT + SELECT_GAP)
            m.cells(listOf("", ""), listOf(true, true), -1)
        } else {
            m.open(MenuForm.Sheet, "about", ABOUT_LINES, AT + SELECT_GAP, readOnly = true)
            m.cells(ABOUT_LINES.map { "" }, ABOUT_LINES.map { true }, -1)
        }
        m.frame(px(Tok.statusTop + Tok.statusHeight, s.stdPpu), h)
        return m
    }

    private fun scene(dev: Dev, k: Kind): Triple<Bitmap, Scale, Regions> {
        val s = scale(dev.window(k.nav), k.nav, Surface.Page)
        val meas = settingMeasure(s, fonts, unitDensity, covers, false)
        val ps = panes(dev, s, meas, k.scanning, k)
        val run = Run(ps, Spot(OUTPUT, 0, 0))
        val chrome = settingsChrome(chromeOf(measurer, fonts, s, unitDensity, "settings", PIVOTS, covers), HeaderLook.Settings).also { it.select(OUTPUT) }
        val swapAt = SELECT + Tok.motion_t2Swap.toLong()
        val shown = (swapAt + STEP - 1) / STEP * STEP
        var switchFade = 1f
        val acts = k.acts.toMutableList()
        val key = k.edit
        if (key != null) {
            val p = editPivot[key] ?: EFFECTS
            val row = (if (p == OUTPUT) output(dev) else effects(null)).indexOfFirst { it.title == editRow(key).title }
            acts += AT to { r: Run, t: Long -> r.focusOn(p, row, t) }
        }
        if (k.rate > 0 || k.nout) acts += AT to { r: Run, t: Long -> r.focusOn(OUTPUT, output(dev).lastIndex, t) }
        if (k.switchTo >= 0) {
            acts += AT to { r: Run, t: Long ->
                switchFade = r.fade.at(t)
                r.showPivot(k.switchTo, t)
                chrome.switchTo(k.switchTo, t, 1)
            }
        }
        val pending = acts.sortedBy { it.first }.toMutableList()
        run.fade.show(shown)
        var t = shown
        while (t <= k.end) {
            while (pending.isNotEmpty() && pending.first().first <= t) {
                val (at, act) = pending.removeAt(0)
                act(run, at)
            }
            run.fade.track(run.on(), run.moving(t), t)
            t += STEP
        }
        while (pending.isNotEmpty()) {
            val (at, act) = pending.removeAt(0)
            act(run, at)
        }
        if (k.switchTo < 0) chrome.select(run.pivot)
        val now = k.end
        val bands = groundBands(dev.h, false)
        val rules = if (dev === r1 && k.name == T5_SHOT) listOf("page.thumb" to THUMB_565) else emptyList()
        val rec = Regions(boardOf.getValue(dev), dev.w, dev.h, s, rules).also {
            it.residual = true
            it.residualWhy = QUIET
        }
        val img = ImageBitmap(dev.w, dev.h)
        val w = dev.w
        CanvasDrawScope().draw(unitDensity, LayoutDirection.Ltr, Canvas(img), Size(dev.w.toFloat(), dev.h.toFloat())) {
            pageGround(bands, accent)
            val pm = PivotMotion().also { it.begin(AT, 1) }
            if (k.switchTo >= 0 && pm.switching(now)) {
                val rowsIn = pm.entering(now)
                val side = if (rowsIn) k.switchTo else OUTPUT
                val dx = pm.dx(now, s.ppu).toFloat()
                val off = if (rowsIn) run.off(now) else 0
                translate(dx, 0f) {
                    rec.move(dx, 0f) {
                        layer(rec, pm.alpha(now), Paint()) {
                            pane(ps[side], off, 0, rec, "page")
                        }
                    }
                }
                val tf = (if (pm.thumbIn(now)) run.fade.at(now) else switchFade) * pm.thumbAlpha(now)
                thumbOfPane(s, ps[side], off, tf, rec, bands)
            } else if (k.sheet >= 0 || k.edit != null) {
                val m = sheetOf(k, s, dev.h)
                val ink = menuInk(measurer, fonts, m, s, unitDensity, false, covers)
                val plan = m.plan(ink)
                m.settle(plan)
                val p = ps[run.pivot]
                val opened = if (k.edit != null) AT + SELECT_GAP else now
                val lift = if (k.edit != null) settingsLift(p.tops.toIntArray(), p.heights.toIntArray(), run.focus, run.target(), p.top, m.panelTop - px(Tok.gutter, s.ppu), px(Tok.gutter, s.ppu)) else 0
                if (lift > 0) run.lift(opened, lift)
                val o = Overlay(OverKind.Sheet).also { it.open(AT + SELECT_GAP + if (lift > 0) Tok.motion_scroll.toLong() else 0L) }
                val off = if (lift > 0) run.off(now) else run.off(opened)
                val scrim = o.sheet(now).scrim
                rec.under(KitInk.bg, scrim) {
                    rec.fade(1 - scrim) {
                        pane(p, off, run.focus, rec, "page", if (k.edit != null) run.focus else -1)
                        thumbOfPane(s, p, off, run.fade.at(opened), rec, bands)
                        chrome(chrome, now)
                        rec.chrome("chrome", chrome, now, w)
                    }
                }
                menuLayer(m, ink, plan, o, s, now, accent, false, Paint())
                rec.menuLayer("sheet", m, ink, plan, o, s, now, w, dev.h, accent, false)
                return@draw
            } else {
                pane(ps[run.pivot], run.off(now), run.focus, rec, "page")
                thumbOfPane(s, ps[run.pivot], run.off(now), run.fade.at(now), rec, bands)
            }
            chrome(chrome, now)
            rec.chrome("chrome", chrome, now, w)
        }
        return Triple(img.asAndroidBitmap(), s, rec)
    }

    @Test
    fun settingsParityScenes() {
        val f = "settings"
        for (k in kinds + editKinds) {
            val tiles = listOf(a105, r1).filter { !k.r1Only || it === r1 }.map { dev ->
                val (bmp, s, rec) = scene(dev, k)
                val id = "${boardOf.getValue(dev)}-${k.name}"
                render.tile(f, id, dev.label, listOf(render.facts(dev, k.nav, s), k.note), bmp, emptyList(), s.stdPpu, rec)
            }
            render.write(Sheet(f, k.name, listOf("Settings rows as funeOS draws them at ACCENT ON, hue ${Accent.defaultHue} (funeOS ui/settings.cpp, ui/rows.cpp)."), tiles))
        }
        render.index(f, listOf(
            "# Settings parity scenes", "",
            "- one sheet per funeOS settings shot kind, A105 and R1 tiles named `<board>-<kind>`, each paired with the funeOS shot of that name",
            "- the rows are funeOS's own rows of each board (funeOS v0.4.5 has no AUTO NOW PLAYING row), drawn through the kit settings rows; funeplayer's page builds its own rows",
            "- ACCENT ON at hue ${Accent.defaultHue}, as the shots are; funeplayer's pages stay at ACCENT OFF",
            "- the editkey scenes open the value sheet through funeplayer's `valueSheet` of its own row and step it as funeOS's knob does (down at +500 ms, or up every 120 ms), the sheet drawn by the kit menu; CROSSFADE applies live to its row, the others keep the row value",
            "- the rate scenes focus SAMPLE RATE with the playing rate on its value, R1 only (funeOS renders them on R1 only, as DSD OUTPUT)",
            "- every tile has `<tile>.regions.json` beside it for `kit/tools/inkband.py`, residual on",
        ))
    }

    companion object {
        private const val STEP = 16L
        private const val SELECT = 1720L
        private const val AT = 3520L
        private const val KNOB = 120L
        private const val SHOT = 500L
        private const val SELECT_GAP = 20L
        private const val EDIT_GAP = 480L
        private const val RATE_44 = 44100
        private const val RATE_384 = 384000
        private val SOUND = Sound(false, 0, ReplayGain.Off, 0f, Crossfeed.Off, WIDTH_OFF, Tube.Off, Output.System, null, null, null)
        private const val WIDTH_OFF = 100
        private const val FOCUS_GAP = 600L
        private const val PIVOT_REST = 1200L
        private const val PIVOT_OUT_SHOT = 150L
        private const val PIVOT_IN_SHOT = 450L
        private const val OUTPUT = 0
        private const val EFFECTS = 1
        private const val LIBRARY = 2
        private const val T5_SHOT = "settings-150-pivot-effects"
        private const val THUMB_565 = "the R1 reference is RGB565: 150 ms into the T5 the effects list thumb is one red step (8 levels) over its stepped accent ground, which the measured ground masks row by row unlike this gradient ground, where funeplayer's thumb reads 4 levels over its ground"
        private const val SYSTEM = 7
        private const val RESUME_ROW = 3
        private const val SCROBBLE_ROW = 3
        private const val ABOUT_ROW = 4
        private const val FOLDERS = 0
        private const val ABOUT = 1
        private const val SONGS = 1293
        private const val ROOT = "/mnt/fd/root"
        private const val DOT_RULE = "folders starting with . are left out"
        private val ABOUT_LINES = listOf("fune shot", "seilent", "/usr/bin/funeos")
        private val PIVOTS = listOf("output", "effects", "library", "display", "screens", "power", "connect", "system")
        private val MAX_VOLUME = (1..20).map { (it * 5).toString() }
        private val POWER_ON = listOf("last", "1") + MAX_VOLUME
        private val A105_FILTERS = listOf("fast", "fast phase", "slow", "slow phase")
        private val R1_FILTERS = A105_FILTERS + "nos"
        private const val QUIET = "the funeOS settings page draws only its chrome, rows, subs and thumb here, so every row ink falls in a region window or a text band"
    }
}
