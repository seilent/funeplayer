package net.seilent.funeplayer.launcher.sheet

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.Nav
import net.seilent.funekit.Roles
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Accent
import net.seilent.funekit.kit.Covers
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
import net.seilent.funekit.kit.thumb
import net.seilent.funekit.kit.toast
import net.seilent.funekit.kit.toastSurface
import net.seilent.funekit.kit.word
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funekit.sheet.Dev
import net.seilent.funekit.sheet.Phones
import net.seilent.funekit.sheet.Render
import net.seilent.funekit.sheet.Sheet
import net.seilent.funekit.sheet.Tile
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.PlayPrefs
import net.seilent.funekit.api.PlayThrough
import net.seilent.funekit.api.Row
import net.seilent.funekit.api.ScrobbleService
import net.seilent.funekit.api.ScrobbleView
import net.seilent.funekit.api.engine.Crossfeed
import net.seilent.funekit.api.engine.Format
import net.seilent.funekit.api.engine.Output
import net.seilent.funekit.api.engine.Outputs
import net.seilent.funekit.api.engine.ReplayGain
import net.seilent.funekit.api.engine.Sound
import net.seilent.funekit.api.engine.Tube
import net.seilent.funekit.artist.PickLink
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funeplayer.launcher.ui.laidNav
import net.seilent.funeplayer.settings.folders
import net.seilent.funekit.screens.settings.HeaderLook
import net.seilent.funekit.screens.settings.RESCAN_HEADER
import net.seilent.funekit.screens.settings.RescanId
import net.seilent.funekit.screens.settings.RescanModel
import net.seilent.funekit.screens.settings.SettingSheet
import net.seilent.funekit.screens.settings.SettingsId
import net.seilent.funekit.screens.settings.SettingsModel
import net.seilent.funekit.screens.settings.settingsChrome
import net.seilent.funekit.screens.settings.rescanContent
import net.seilent.funekit.screens.settings.rescanDraw
import net.seilent.funekit.screens.settings.settingsDraw
import net.seilent.funekit.screens.settings.valueSheet
import net.seilent.funeplayer.ui.settings.CardSpace
import net.seilent.funeplayer.ui.settings.Clock
import net.seilent.funeplayer.ui.settings.Look
import net.seilent.funeplayer.ui.settings.MADE_OFF
import net.seilent.funeplayer.ui.settings.SettingKey
import net.seilent.funeplayer.ui.settings.SettingsBlock
import net.seilent.funeplayer.ui.settings.SettingsCredit
import net.seilent.funeplayer.ui.settings.SettingsFolder
import net.seilent.funeplayer.ui.settings.SettingsInfo
import net.seilent.funeplayer.ui.settings.SettingsPick
import net.seilent.funeplayer.ui.settings.SettingsSource
import net.seilent.funeplayer.ui.settings.SettingsUse
import net.seilent.funeplayer.ui.settings.aboutSheet
import net.seilent.funeplayer.ui.settings.artistsSheet
import net.seilent.funeplayer.ui.settings.blockedSheet
import net.seilent.funeplayer.ui.settings.clearSheet
import net.seilent.funeplayer.ui.settings.creditsSheet
import net.seilent.funeplayer.ui.settings.dopWarning
import net.seilent.funeplayer.ui.settings.foldersSheet
import net.seilent.funeplayer.ui.settings.loadingSheet
import net.seilent.funeplayer.ui.settings.noPhotoSheet
import net.seilent.funeplayer.ui.settings.photoSheet
import net.seilent.funeplayer.ui.settings.pickSheet
import net.seilent.funeplayer.ui.settings.pickedRowSheet
import net.seilent.funeplayer.ui.settings.pickedSheet
import net.seilent.funeplayer.ui.settings.rebuildSheet
import net.seilent.funeplayer.ui.settings.removeFoldersSheet
import net.seilent.funeplayer.ui.settings.removeSheet
import net.seilent.funeplayer.ui.settings.scrobbleSheet
import net.seilent.funeplayer.ui.settings.settingRows
import net.seilent.funeplayer.ui.settings.sleepSheet
import net.seilent.funeplayer.ui.settings.sourceSheet
import net.seilent.funeplayer.ui.settings.throughSheet
import net.seilent.funeplayer.ui.settings.unblockSheet
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import net.seilent.funekit.kit.Ink as KitInk

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class SettingsReviewSheetTest {
    private val render = Render(File("build/sheets"))
    private val unitDensity = Density(1f)
    private val fonts = createFontFamilyResolver(RuntimeEnvironment.getApplication())
    private val measurer = TextMeasurer(fonts, unitDensity, LayoutDirection.Ltr)
    private val covers = Covers(RuntimeEnvironment.getApplication().resources)
    private val r1 = Dev("480x800", "funeOS R1 board", 480, 800, listOf(Nav.None, Nav.Buttons))
    private val a105 = Dev("720x1280", "funeOS A105 board", 720, 1280, listOf(Nav.None, Nav.Buttons))
    private val boardOf = mapOf(r1 to "r1", a105 to "a105")

    init {
        KitInk.scheme = Scheme.Dark
    }

    private val info: SettingsInfo by lazy {
        val fake = frozenFake(FakeSet.Unavailable)
        val songs = runBlocking { fake.library.view().page(Listing.Songs, 0, 0).total }
        SettingsInfo(folders(fake.library.roots.value), false, songs, VERSION, homeHeld = true, homeOffered = true, madeUp = MADE_OFF)
    }

    private class Scene(
        val id: String,
        val note: String,
        val pivot: String,
        val key: SettingKey,
        val ref: String?,
        val sheet: ((SettingsInfo) -> SettingSheet)? = null,
        val output: Format? = null,
        val with: (SettingsInfo) -> SettingsInfo = { it },
        val look: Look = REF_LOOK,
        val toast: Pair<String, String>? = null,
    )

    private val sound = Sound(false, 0, ReplayGain.Off, 0f, Crossfeed.Off, WIDTH_OFF, Tube.Off, Output.System, null, null, null)
    private val dac = Outputs(listOf(Output.System, Output.BitPerfect, Output.Usb), dac = "Demo DAC", asks = true)
    private val played: (SettingsInfo) -> SettingsInfo = { it.copy(sound = sound, usbAsk = true, outputs = Outputs(listOf(Output.System, Output.BitPerfect))) }
    private val keyed: (SettingsInfo) -> SettingsInfo = { it.copy(scrobble = ScrobbleView(appKey = true)) }
    private val photoOn: (SettingsInfo) -> SettingsInfo = { it.copy(photo = true) }
    private val sourced: (SettingsInfo) -> SettingsInfo = { it.copy(photo = true, photoSources = SOURCES) }
    private val keySet: (SettingsInfo) -> SettingsInfo = { it.copy(photo = true, photoSources = KEYED) }
    private val on350 = REF_LOOK.copy(accentOff = false)
    private val on120 = REF_LOOK.copy(accentHue = HUE, accentOff = false)
    private val accentSheet: (SettingsInfo) -> SettingSheet = { valueSheet(rowOf(it, SettingKey.Accent)) }
    private val sleepOn: (SettingsInfo) -> SettingsInfo = { it.copy(sleep = true) }
    private val modesOn: (SettingsInfo) -> SettingsInfo = { it.copy(modes = PlayPrefs()) }
    private val signed = ScrobbleView(lastFm = true, lastFmUser = "funefan", listenBrainz = true, listenBrainzNote = "invalid", appKey = true)

    private fun rowOf(i: SettingsInfo, k: SettingKey) = settingRows(i).flatMap { it.rows }.first { it.key == k.name }

    private val scenes = listOf(
        Scene("library", "the library pivot, LIBRARY FOLDERS focused, then RESCAN LIBRARY, PLAY THROUGH `off` and RESUME `position`", LIB, SettingKey.Folders, "settings-1200-pivot-library", with = modesOn),
        Scene("focus-resume", "the library pivot with RESUME focused: `position`, `restores the queue at power on`", LIB, SettingKey.Resume, "settings-500-focus-resume", with = modesOn),
        Scene("system", "the system pivot with DEFAULT HOME, LISTENBRAINZ, LYRICS ONLINE, MADE UP LIBRARY and ABOUT", SYS, SettingKey.DefaultHome, "settings-1200-pivot-system"),
        Scene("display", "the display pivot at its defaults: BACKGROUND black on the black ground, ACCENT OFF with its white swatch, CLOCK 24h, BATTERY PERCENT off, STATUS VOLUME off", DIS, SettingKey.Accent, "settings-1200-pivot-display-black-accentoff", look = Look()),
        Scene("display-350", "the display pivot at hue 350: the swatch in the accent over the tinted ground", DIS, SettingKey.Accent, null, look = on350),
        Scene("display-120", "the display pivot at hue 120 with CLOCK 12h, BATTERY PERCENT on and STATUS VOLUME on", DIS, SettingKey.Accent, null, look = REF_LOOK.copy(accentHue = HUE, accentOff = false, clock = Clock.H12, percent = true, volume = true)),
        Scene("display-clock", "the display pivot at ACCENT OFF with CLOCK focused, so the ACCENT swatch shows unfocused at the value alpha", DIS, SettingKey.Clock, null),
        Scene("display-clock-350", "the display pivot at hue 350 with CLOCK focused, the ACCENT swatch unfocused", DIS, SettingKey.Clock, null, look = on350),
        Scene("accent-sheet", "the ACCENT sheet at ACCENT OFF: off then the 36 hue swatches, the focus border on off, the current", DIS, SettingKey.Accent, null, accentSheet),
        Scene("accent-sheet-350", "the ACCENT sheet at hue 350: the focus border on 350, the current", DIS, SettingKey.Accent, null, accentSheet, look = on350),
        Scene("accent-sheet-120", "the ACCENT sheet at hue 120: the focus border on 120, the current", DIS, SettingKey.Accent, null, accentSheet, look = on120),
        Scene("screens", "the screens pivot with SAVER `on`, `CHARGE shows it on external power`, SAVER BLUR `off`, `blurs the photo behind the saver`, QUICKPLAY `on`, `the tile panel left of home`, ARTIST PHOTO `on`, `drawn behind now playing`, then ART CREDITS; NAV BAR shows on 3 button windows only (`navbar-screens`); GESTURES `off` last, not on gesture navigation", SCR, SettingKey.Quickplay, null, with = photoOn),
        Scene("screens-350", "the screens pivot at hue 350 with QUICKPLAY `off`", SCR, SettingKey.Quickplay, null, with = photoOn, look = REF_LOOK.copy(accentOff = false, quickplay = false)),
        Scene("screens-120", "the screens pivot at hue 120", SCR, SettingKey.Quickplay, null, with = photoOn, look = on120),
        Scene("screens-lock", "the screens pivot with SAVER first, then LOCKSCREEN `on`, no sub, then SAVER BLUR, QUICKPLAY, ARTIST PHOTO and ART CREDITS; NAV BAR `off` here, shown on 3 button windows only (`navbar-screens-lock`)", SCR, SettingKey.ScreenLock, null, with = { photoOn(it).copy(lockRow = true) }, look = REF_LOOK.copy(lock = true, navBar = false)),
        Scene("artist-photo", "the ARTIST PHOTO value sheet: off, on, the mark on on", SCR, SettingKey.ArtistPhoto, null, { valueSheet(rowOf(it, SettingKey.ArtistPhoto)) }, with = photoOn),
        Scene("art-credits", "the ART CREDITS sheet: a card credit, a commons credit with its license, a long credit", SCR, SettingKey.ArtCredits, null, { creditsSheet(CREDITS) }, with = photoOn),
        Scene("art-credits-none", "the ART CREDITS sheet with no credits", SCR, SettingKey.ArtCredits, null, { creditsSheet(emptyList()) }, with = photoOn),
        Scene("photo-sheet", "the held photo sheet over the screens pivot: the artist, `commons, Jane Doe`, ART CREDITS", SCR, SettingKey.ArtCredits, null, { photoSheet("Utada Hikaru", "commons", "Jane Doe") }, with = photoOn),
        Scene("photo-sheet-picked", "the held photo sheet of a picked gallery photo: `gallery`, BLOCK IMAGE, PICK IMAGE, UNDO PICK, ART CREDITS", SCR, SettingKey.ArtCredits, null, { photoSheet("Utada Hikaru", "gallery", "", block = true, pick = true, picked = true) }, with = photoOn),
        Scene("no-photo-sheet", "the hold on now playing with no photo: the tagged artists and PICK IMAGE", SCR, SettingKey.ArtCredits, null, { noPhotoSheet("Ado, Eve") }, with = photoOn),
        Scene("artists-sheet", "PICK IMAGE with two artists: one mixed row per artist", SCR, SettingKey.ArtCredits, null, { artistsSheet("Ado, Eve", listOf("Ado", "Eve")) }, with = photoOn),
        Scene("pick-sheet", "the pick sheet: PASTE LINK, BROWSE, FROM GALLERY", SCR, SettingKey.ArtCredits, null, { pickSheet("Utada Hikaru") }, with = photoOn),
        Scene("pick-loading", "an offer resolving: the lead line `loading`, then CANCEL", SCR, SettingKey.ArtCredits, null, { loadingSheet("Utada Hikaru") }, with = photoOn),
        Scene("no-photo-sheet-long", "the hold with no photo on a long tagged line of five artists, over PICK IMAGE", SCR, SettingKey.ArtCredits, null, { noPhotoSheet(LONG_ARTISTS) }, with = photoOn),
        Scene("artists-sheet-long", "PICK IMAGE on the same long line: its title over five mixed rows", SCR, SettingKey.ArtCredits, null, { artistsSheet(LONG_ARTISTS, LONG_NAMES) }, with = photoOn),
        Scene("pick-refused", "a refused offer: the loading sheet gone and the `not an image` toast over the artist", SCR, SettingKey.ArtCredits, null, with = photoOn, toast = PickLink.NOT_IMAGE to "Utada Hikaru"),
        Scene("screens-picked", "the screens pivot with PICKED `2` before BLOCKED `1`", SCR, SettingKey.ArtPicked, null, with = { photoOn(it).copy(picked = 2, blocked = 1) }),
        Scene("picked-list", "the PICKED sheet: a gallery pick, a deezer pick, a broken link and a none pick", SCR, SettingKey.ArtPicked, null, { pickedSheet(PICKS) }, with = { photoOn(it).copy(picked = PICKS.size) }),
        Scene("picked-row", "a broken link's pick sheet: UNDO PICK, TRY AGAIN", SCR, SettingKey.ArtPicked, null, { pickedRowSheet(PICKS[2]) }, with = { photoOn(it).copy(picked = PICKS.size) }),
        Scene("screens-sources", "the screens pivot with a row per photo source after ARTIST PHOTO: DEEZER `off`, COMMONS `on`, FANART.TV `no key`, YOUTUBE `on`", SCR, SettingKey.PhotoCommons, null, with = sourced),
        Scene("source-sheet", "the COMMONS source sheet: off, on, move up, move down, clear photos, the mark on on", SCR, SettingKey.PhotoCommons, null, { sourceSheet(SOURCES[1], 1, SOURCES.size) }, with = sourced),
        Scene("source-key", "the FANART.TV source sheet with no key: off, on, move up, move down, key `not set`", SCR, SettingKey.PhotoFanartTv, null, { sourceSheet(SOURCES[2], 2, SOURCES.size) }, with = sourced),
        Scene("source-key-set", "the FANART.TV source sheet with its key set: key `set`, then CLEAR KEY", SCR, SettingKey.PhotoFanartTv, null, { sourceSheet(KEYED[2], 2, KEYED.size) }, with = keySet),
        Scene("blocked-list", "the BLOCKED sheet: two blocked images by artist with their source, then a wrong artist", SCR, SettingKey.ArtBlocked, null, { blockedSheet(BLOCKS) }, with = { photoOn(it).copy(blocked = BLOCKS.size) }),
        Scene("blocked-row", "a blocked image's sheet: UNBLOCK", SCR, SettingKey.ArtBlocked, null, { unblockSheet(BLOCKS[0]) }, with = { photoOn(it).copy(blocked = BLOCKS.size) }),
        Scene("screens-cache", "the screens pivot with CLEAR CACHE `1.5 mb`", SCR, SettingKey.ClearCache, null, with = { photoOn(it).copy(cache = CACHE) }),
        Scene("clear-cache", "the CLEAR CACHE ask: `3 photos, 1.5 mb`, CLEAR CACHE, KEEP CACHE, the focus on KEEP CACHE", SCR, SettingKey.ClearCache, null, { clearSheet(null, CACHE) }, with = { photoOn(it).copy(cache = CACHE) }),
        Scene("pick-unreachable", "an offer whose preview will not read: the loading sheet gone and the `link not reachable` toast over the artist", SCR, SettingKey.ArtCredits, null, with = photoOn, toast = PickLink.UNREACHABLE to "Utada Hikaru"),
        Scene("output-nodac", "the output pivot with no DAC: OUTPUT, USB DAC none, SAMPLE RATE", OUT, SettingKey.Output, "settings-500", with = played),
        Scene("output-dac", "a DAC attached: its name and no sub", OUT, SettingKey.UsbDac, null, with = { played(it).copy(outputs = dac) }),
        Scene("output-permission", "a DAC with no USB permission: the note `no permission`", OUT, SettingKey.UsbDac, null, with = { played(it).copy(outputs = dac.copy(usbWhy = "no permission")) }),
        Scene("output-replug", "after leaving USB direct: the note `replug the dac`", OUT, SettingKey.UsbDac, null, with = { played(it).copy(outputs = dac.copy(usbWhy = "replug the dac", asks = false)) }),
        Scene("output-micoff", "a grant Android withholds from a DAC that can record: `microphone off`", OUT, SettingKey.UsbDac, null, with = { played(it).copy(outputs = dac, micOff = true) }),
        Scene("output-dsd", "on USB direct with a DAC that takes DoP: DSD OUTPUT, playing 44100", OUT, SettingKey.DsdOutput, "settings-500-editkey-dsdoutput", output = Format(OUT_RATE, OUT_BITS, 2), with = { played(it).copy(sound = sound.copy(output = Output.Usb), outputs = dac.copy(asks = false, dop = false)) }),
        Scene("output-sheet", "the OUTPUT value sheet: android, bit perfect, usb direct, the mark on android", OUT, SettingKey.Output, null, { valueSheet(rowOf(it, SettingKey.Output)) }, with = { played(it).copy(outputs = dac) }),
        Scene("dop-warning", "the first DSD OUTPUT dop pick on a DAC: the warning dialog, its last line sends DSD", OUT, SettingKey.DsdOutput, null, { dopWarning() }, with = { played(it).copy(sound = sound.copy(output = Output.Usb), outputs = dac.copy(asks = false, dop = false)) }),
        Scene("effects", "the effects pivot: CORRECTION EQ, EQ, CROSSFEED, TUBE, STEREO WIDTH, REPLAYGAIN, CROSSFADE", EFF, SettingKey.Eq, "settings-1200-pivot-effects", with = played),
        Scene("vs1-crossfeed", "the CROSSFEED value sheet", EFF, SettingKey.Crossfeed, "settings-500-editkey-crossfeed", { valueSheet(rowOf(it, SettingKey.Crossfeed)) }, with = played),
        Scene("vs1-tube", "the TUBE value sheet", EFF, SettingKey.Tube, "settings-500-editkey-tube", { valueSheet(rowOf(it, SettingKey.Tube)) }, with = played),
        Scene("vs1-width", "the STEREO WIDTH value sheet", EFF, SettingKey.Width, "settings-500-editkey-width", { valueSheet(rowOf(it, SettingKey.Width)) }, with = played),
        Scene("vs1-replaygain", "the REPLAYGAIN value sheet", EFF, SettingKey.ReplayGain, "settings-500-editkey-replaygain", { valueSheet(rowOf(it, SettingKey.ReplayGain)) }, with = played),
        Scene("vs1-crossfade", "the CROSSFADE step sheet high to low", EFF, SettingKey.XFade, "settings-500-editkey-crossfade-2", { valueSheet(rowOf(it, SettingKey.XFade)) }, with = played),
        Scene("system-scrobble", "LAST.FM signed in as its user, LISTENBRAINZ signed in to no user with a note", SYS, SettingKey.LastFm, "settings-500-focus-scrobble", with = { keyed(it).copy(scrobble = signed) }),
        Scene("system-signin", "LAST.FM and LISTENBRAINZ off, before a sign in", SYS, SettingKey.ListenBrainz, null, with = keyed),
        Scene("lastfm", "the last.fm sheet: off, on, sign out with the user", SYS, SettingKey.LastFm, null, { scrobbleSheet(ScrobbleService.LastFm, it) }, with = { keyed(it).copy(scrobble = signed) }),
        Scene("madeup", "the MADE UP LIBRARY sheet of the debug build: off, main, huge", SYS, SettingKey.MadeUp, null, { valueSheet(rowOf(it, SettingKey.MadeUp)) }),
        Scene("folders", "the library folders sheet: two picked folders, one not present, then the dot folder note, as lines, then add folder and remove folder", LIB, SettingKey.Folders, "settings-500-folders", { foldersSheet(it) }),
        Scene("folders-remove", "the remove folder sheet: each folder by the name its line shows, a pick asks remove folder?", LIB, SettingKey.Folders, null, { removeFoldersSheet(it) }),
        Scene("folders-remove-many", "the remove folder sheet with the eight folders, one long name and one not present: no pins, so its rows scroll; whether the long name is cut", LIB, SettingKey.Folders, null, { removeFoldersSheet(it) }, with = { it.copy(folders = MANY) }),
        Scene("folders-many", "the library folders sheet with eight folders, one long name and one not present: the lines pass the sheet's frame, add folder focused", LIB, SettingKey.Folders, null, { foldersSheet(it) }, with = { it.copy(folders = MANY) }),
        Scene("remove", "the remove folder? confirm from the remove folder sheet", LIB, SettingKey.Folders, null, { removeSheet(it.folders.first()) }),
        Scene("rebuild-confirm", "the read every file again? confirm from a held RESCAN LIBRARY, the focus on cancel; no funeOS shot of this dialog in the set, unpaired", LIB, SettingKey.Rescan, null, { rebuildSheet() }),
        Scene("about-playing", "the about sheet, playing, with the card and donate", SYS, SettingKey.About, "settings-500-about", { aboutSheet(it) }, Format(OUT_RATE, OUT_BITS, 2), with = { it.copy(card = CARD) }),
        Scene("about-card-short", "the about sheet where the card's free and total space does not fit: free only", SYS, SettingKey.About, null, { aboutSheet(it) { _, _ -> false } }, with = { it.copy(card = CARD) }),
        Scene("about-idle", "the about sheet, nothing playing, with donate", SYS, SettingKey.About, "settings-500-about", { aboutSheet(it) }),
        Scene("vs1-playthrough", "the PLAY THROUGH value sheet: off, folders, albums, playlist, library, the mark on off; no funeOS shot of this sheet in the set, unpaired", LIB, SettingKey.PlayThrough, null, { valueSheet(rowOf(it, SettingKey.PlayThrough)) }, with = modesOn),
        Scene("vs1-resume", "the RESUME value sheet: off, track, position, the mark on position; no funeOS shot of this sheet in the set, unpaired", LIB, SettingKey.Resume, null, { valueSheet(rowOf(it, SettingKey.Resume)) }, with = modesOn),
        Scene("playlist-sheet", "the `playlist` sheet of PLAY THROUGH: favorites, then the playlists, the mark on the list in use; no funeOS shot of this sheet in the set, unpaired", LIB, SettingKey.PlayThrough, null, { throughSheet(LISTS, Listing.PlaylistTracks(LISTS[1].id)) }, with = { it.copy(modes = PlayPrefs(PlayThrough.Playlist, Listing.PlaylistTracks(LISTS[1].id))) }),
        Scene("playlist-loading", "the `playlist` sheet while the lists are read: `loading`; no funeOS shot of this sheet in the set, unpaired", LIB, SettingKey.PlayThrough, null, { throughSheet(null, null) }, with = modesOn),
        Scene("power", "the power pivot: SLEEP TIMER `off`, then ON WHILE CHARGING and ON WHILE PLAYING `off` with their subs; no funeOS shot of this pivot in the set, unpaired", POW, SettingKey.Sleep, null, with = sleepOn),
        Scene("sleep-sheet", "the SLEEP TIMER sheet while off: `120 min` down to `15 min`, then `off`, the focus and the mark on `off`; no funeOS shot of this sheet in the set, unpaired", POW, SettingKey.Sleep, null, { sleepSheet(it, true) }, with = sleepOn),
        Scene("sleep-sheet-running", "the SLEEP TIMER sheet with 45 min left: the lead `45 min left`, the focus and the mark on `45 min`, the row `45 min left`; no funeOS shot of this sheet in the set, unpaired", POW, SettingKey.Sleep, null, { sleepSheet(it, true) }, with = { sleepOn(it).copy(sleepLeft = 45) }),
    )

    private fun draw(dev: Dev, block: DrawScope.() -> Unit): Bitmap {
        val img = ImageBitmap(dev.w, dev.h)
        CanvasDrawScope().draw(unitDensity, LayoutDirection.Ltr, Canvas(img), Size(dev.w.toFloat(), dev.h.toFloat())) {
            drawRect(KitInk.bg)
            block()
        }
        return img.asAndroidBitmap()
    }

    private fun page(dev: Dev, nav: Nav, sc: Scene, laid: Nav = nav): Pair<Bitmap, Scale> {
        val s = scale(dev.window(nav), laid, Surface.Page)
        val i = sc.with(info.copy(output = sc.output, look = sc.look, navRow = nav == Nav.Buttons, gestureRow = nav != Nav.Gesture))
        val off = sc.look.accentOff
        val accent = Accent.color(sc.look.accentHue, off)
        val m = SettingsModel(0L, SettingsId(SETTINGS)).also { it.pivots = settingRows(i) }
        val d = settingsDraw(m, s, measurer, fonts, unitDensity, covers, accent, off)
        val pv = m.names.indexOf(sc.pivot)
        m.pivot = pv
        val rows = m.rows(pv)
        m.pane(pv).focus.set(rows.indexOfFirst { it.key == sc.key.name }.coerceAtLeast(0), rows.size, 0L, false)
        val c = settingsChrome(chromeOf(measurer, fonts, s, unitDensity, SETTINGS, m.names, covers), HeaderLook.Settings).also { it.select(pv) }
        val sheet = sc.sheet?.invoke(i)
        KitInk.scheme = if (sc.look.black) Scheme.Black else Scheme.Dark
        val bmp = try {
            draw(dev) {
                pageGround(groundBands(dev.h, off), accent)
                with(d) { content(pv, 0) { r -> m.look(pv, r, NOW) } }
                d.thumbAt(pv, 0)?.let { thumb(it, 1f) }
                chrome(c, NOW)
                if (sheet != null) {
                    val menu = Menu()
                    menu.open(sheet.form, sheet.title, sheet.items, 0L, sheet.readOnly, sheet.mixedRow, sheet.mixedTitle, lead = sheet.lead)
                    if (sheet.focus >= 0) menu.value(sheet.focus, sheet.mark, sheet.wrap, 0L)
                    if (sheet.values.isNotEmpty() || sheet.mixed.isNotEmpty()) menu.cells(sheet.values, sheet.mixed, -1)
                    if (sheet.swatches.isNotEmpty()) menu.swatches(sheet.swatches)
                    menu.frame(px(Tok.statusTop + Tok.statusHeight, s.stdPpu), dev.h)
                    val ink = menuInk(measurer, fonts, menu, s, unitDensity, off, covers)
                    val plan = menu.plan(ink)
                    menu.settle(plan)
                    val o = Overlay(if (sheet.form == MenuForm.Sheet) OverKind.Sheet else OverKind.Dlg).also { it.open(0L) }
                    menuLayer(menu, ink, plan, o, s, NOW, accent, off, Paint())
                }
                sc.toast?.let { (a, b) ->
                    val shown = Toast().also { it.show(0L, a, b) }
                    val ink = ToastInk(
                        measurer.word(shown.artist, Roles.toastArtist, roleStyle(Roles.toastArtist, s, unitDensity, KitInk.white), fonts, unitDensity, null, s.board.fontHanMinPx),
                        measurer.word(shown.title, Roles.toastTitle, roleStyle(Roles.toastTitle, s, unitDensity, KitInk.white), fonts, unitDensity, null, s.board.fontHanMinPx),
                    )
                    shown.frame(ToastPlace.Bottom, toastSurface(s, s.navOn), 0L)
                    shown.frame(ToastPlace.Bottom, toastSurface(s, s.navOn), TOAST_AT)
                    toast(shown, ink, s, TOAST_AT)
                }
            }
        } finally {
            KitInk.scheme = Scheme.Dark
        }
        return bmp to s
    }

    private fun rescanPage(dev: Dev, nav: Nav): Pair<Bitmap, Scale> {
        val s = scale(dev.window(nav), nav, Surface.Page)
        val off = info.look.accentOff
        val accent = Accent.color(info.look.accentHue, off)
        val m = RescanModel(0L, RescanId()).also {
            it.frame(0L, RESCAN_FOUND)
            it.frame(RESCAN_AT, RESCAN_FOUND)
        }
        val d = rescanDraw(s, measurer, fonts, unitDensity, covers, accent)
        val c = settingsChrome(chromeOf(measurer, fonts, s, unitDensity, RESCAN_HEADER, emptyList(), covers, Roles.settingsItem.case, Roles.settingsItem.weight), HeaderLook.Page)
        val bmp = draw(dev) {
            pageGround(groundBands(dev.h, off), accent)
            rescanContent(d, m.step, m.dots)
            chrome(c, RESCAN_AT)
        }
        return bmp to s
    }

    private fun funeOs(dev: Dev, kind: String?): Tile? {
        val root = System.getenv(REF_ENV) ?: return null
        val board = boardOf[dev] ?: return null
        val f = File(root, "$board/${kind ?: return null}.png").takeIf { it.exists() } ?: return null
        val bmp = BitmapFactory.decodeFile(f.path) ?: return null
        val words = kind.split('-')
        val accent = if ("accentoff" in words) "ACCENT OFF" else "ACCENT ON at hue ${Accent.defaultHue}"
        val ground = if ("black" in words) "BACKGROUND black" else "BACKGROUND gray"
        return render.tile(FOLDER, "funeos-$board-$kind", "funeOS ${dev.label}", listOf("funeOS shot `$board/$kind`, $accent, $ground, its own rows"), bmp, emptyList(), dev.stdPpu)
    }

    @Test
    fun settingsReviewSheets() {
        val devs = listOf(r1 to Nav.None, a105 to Nav.None, Phones.p2160Page to Nav.Gesture)
        val grounds = mapOf("display" to Color(Tok.color_black).toArgb(), "library" to Color(Tok.color_bg).toArgb())
        for (sc in scenes) {
            val tiles = devs.flatMap { (dev, nav) ->
                val (bmp, s) = page(dev, nav, sc)
                grounds[sc.id]?.let { assertEquals("${dev.id}-${sc.id}: the ground of its look in the left margin below the last row", it, bmp.getPixel(0, bmp.height - 1)) }
                val id = "${dev.id}-${sc.id}"
                listOfNotNull(render.tile(FOLDER, id, "funeplayer ${dev.label}", listOf(render.facts(dev, nav, s), sc.note), bmp, emptyList(), s.stdPpu), funeOs(dev, sc.ref))
            }
            val look = if (sc.look.accentOff) "at its ACCENT OFF default" else "at ACCENT hue ${sc.look.accentHue}"
            val pair = if (sc.ref == null) "unpaired" else "beside the funeOS shot when the run has the references"
            render.write(Sheet(FOLDER, sc.id, listOf("Settings: ${sc.note}. funeplayer $look, $pair."), tiles))
        }
        for (nav in listOf(scenes.first(), scenes.first { it.id == "effects" })) {
            val navTiles = listOf(r1 to Nav.Buttons, a105 to Nav.Buttons, Phones.p2160ButtonsPage to Nav.Buttons).flatMap { (dev, n) ->
                val (bmp, s) = page(dev, n, nav)
                listOfNotNull(render.tile(FOLDER, "${dev.id}-navbar-${nav.id}", "funeplayer ${dev.label}, 3 button navigation", listOf(render.facts(dev, n, s), NAV_NOTE), bmp, emptyList(), s.stdPpu), funeOs(dev, NAV_REF))
            }
            render.write(Sheet(FOLDER, "navbar-${nav.id}", listOf("Settings: $NAV_NOTE"), navTiles))
        }
        for (sc in listOf(scenes.first { it.id == "screens" }, scenes.first { it.id == "screens-lock" })) {
            val note = if (sc.look.navBar) NAV_ON_NOTE else NAV_OFF_NOTE
            val navTiles = listOf(r1 to Nav.Buttons, a105 to Nav.Buttons, Phones.p2160ButtonsPage to Nav.Buttons).map { (dev, n) ->
                val (bmp, s) = page(dev, n, sc, laidNav(n, !sc.look.navBar))
                render.tile(FOLDER, "${dev.id}-navbar-${sc.id}", "funeplayer ${dev.label}, 3 button navigation", listOf(render.facts(dev, n, s), note), bmp, emptyList(), s.stdPpu)
            }
            render.write(Sheet(FOLDER, "navbar-${sc.id}", listOf("Settings: $note. Review only, unpaired."), navTiles))
        }
        val rescanTiles = devs.map { (dev, nav) ->
            val (bmp, s) = rescanPage(dev, nav)
            render.tile(FOLDER, "${dev.id}-rescan-page", "funeplayer ${dev.label}", listOf(render.facts(dev, nav, s), RESCAN_NOTE), bmp, emptyList(), s.stdPpu)
        }
        render.write(Sheet(FOLDER, "rescan-page", listOf("Settings: $RESCAN_NOTE. Review only, unpaired."), rescanTiles))
        render.index(FOLDER, listOf(
            "# Settings, funeplayer's page", "",
            "- `library.png`: the page shows only the groups that have settings, `library`, `display`, `screens` and `system`; LIBRARY FOLDERS shows no value; RESCAN LIBRARY reads the song count, `scanning` while a scan runs, a tap opens the rescan page and a hold the rebuild confirm (below); then PLAY THROUGH and RESUME (below)",
            "- `display.png`, `display-350.png`, `display-120.png`, `display-clock.png`, `display-clock-350.png`: BACKGROUND first, `black` by default, `gray` or `black`, no sub, black draws every ground and band on black and gray on gray (the cover widget stays gray), a pick landing once no sheet, move or saver is up; ACCENT with no value and a swatch at the value edge, white under ACCENT OFF, else the hue, dimmed with the value when another row has the focus; CLOCK `24h`, `12h` or `off`; BATTERY PERCENT and STATUS VOLUME `off` or `on`; the page ground tinted at a hue; `display.png` at the defaults on black beside funeOS's `settings-1200-pivot-display-black-accentoff`, the other four on BACKGROUND `gray` and unpaired",
            "- `accent-sheet.png`, `accent-sheet-350.png`, `accent-sheet-120.png`: the `accent` sheet, `off` then the hues 0 to 350, each row its swatch, the focus border on the current (no mark, as funeOS's swatch rows); a pick applies at once and every page takes the accent; unpaired",
            "- `screens.png`, `screens-350.png`, `screens-120.png`, `artist-photo.png`: SAVER first, `on` by default, `off`, `on` or `charge` with `CHARGE shows it on external power`; SAVER BLUR next while no LOCKSCREEN row shows, `off` by default, `off` or `on` with `blurs the photo behind the saver`, on the saver lays the artist photo blurred under its lanes, off it lays the photo sharp; then QUICKPLAY, `on` or `off` with `the tile panel left of home`, off the home shows no peek and takes no swipe toward the tiles; ARTIST PHOTO `on` or `off` with `drawn behind now playing`, its sheet `off`, `on`; on, now playing draws the playing artist's photo from a funeOS card's art, else a photo fetched for the playing artist; then ART CREDITS; NAV BAR only on a 3 button window (`navbar-screens` below); GESTURES last, `off` by default, `off` or `on`, no sub, on a swipe in from a page edge goes back, off it does nothing, not on gesture navigation (the gesture tile here); funeOS's shot of this pivot in the set is v1's `settings-1200-pivot-screens` only, no r1 or a105, unpaired",
            "- `screens-lock.png`: LOCKSCREEN after SAVER on the screens pivot, `on` here, `off` by default, no sub, shown while funeplayer is the default home (always below Android 10); on, the lock page shows at the next screen on, over the keyguard; SAVER BLUR after it; NAV BAR `off` on a 3 button window (`navbar-screens-lock`), then GESTURES; funeOS's shot of this pivot in the set is v1's `settings-1200-pivot-screens` only, no r1 or a105, unpaired",
            "- `art-credits.png`, `art-credits-none.png`: the `art credits` sheet, one row per credit with the artist and its credit (a fetched photo's author and license), a tap on a row with a web page opens it; `no credits` when there are none; funeOS has no such sheet, unpaired",
            "- `photo-sheet.png`: a long press on now playing's photo opens this sheet: the artist, the photo's source and credit, then `art credits`; drawn here over the settings page, so its place over now playing with the photo behind is unreviewed; funeOS shows its artist sheet only with the phone app linked, unpaired",
            "- `photo-sheet-picked.png`, `no-photo-sheet.png`, `no-photo-sheet-long.png`, `artists-sheet.png`, `artists-sheet-long.png`, `pick-sheet.png`, `pick-loading.png`, `pick-refused.png`, `screens-picked.png`, `picked-list.png`, `picked-row.png`: a picked photo's sheet adds `undo pick`; with no photo the hold opens the tagged line over `pick image`, and with no artist the hold is not taken; `pick image` with two or more artists lists them, one mixed row each; the pick sheet holds `paste link`, `browse` and `from gallery`; an offer resolving shows `loading` and `cancel`, a refusal closes it and toasts its reason over the artist, at the bottom over the browse page and at the top over now playing; PICKED before BLOCKED lists each pick by artist, a row's sheet holds `undo pick`, and `try again` for a broken link; drawn over the settings page, unpaired",
            "- `screens-sources.png`, `source-sheet.png`: while ARTIST PHOTO is on, a row per photo source after it in the fetch order, titled its name (`youtube` by its id), `on`, `off` or `no key` (on with its key not set); its sheet `off`, `on`, `move up`, `move down`, and `clear photos` while the source holds photos; funeOS has no such rows, unpaired",
            "- `source-key.png`, `source-key-set.png`: fanart.tv's sheet adds `key`, `not set` or `set`, which opens a plain text entry for the key (the entry is not drawn here), then `clear key` while the key is set; unpaired",
            "- `blocked-list.png`, `blocked-row.png`: BLOCKED lists each blocked image by artist with its source, or `wrong artist` for a photo marked as another artist's; a row's sheet holds `unblock`; unpaired",
            "- `screens-cache.png`, `clear-cache.png`: CLEAR CACHE reads the fetched photos' size; its ask `clear cache?` gives the count and size, `clear cache` and `keep cache`, the focus on `keep cache`; unpaired",
            "- `pick-unreachable.png`: an offer whose preview will not read closes the loading sheet and toasts `link not reachable` over the artist; unpaired",
            "- `system.png`: DEFAULT HOME `on` or `off` with `opens on the home button`, not on the Flip build; LISTENBRAINZ `off`, the user or `sign in`; LYRICS ONLINE `on` or `off`, no sub; MADE UP LIBRARY `off`, `main` or `huge`, the debug build only; ABOUT with the version",
            "- `output-nodac.png`: OUTPUT first, `android`, `bit perfect` (test builds), `usb direct` (a DAC attached, never on the Flip build); the order OUTPUT, USB DAC, DSD OUTPUT, SAMPLE RATE; USB DAC reads `none`; SAMPLE RATE `auto`, or `auto <rate>` while music plays",
            "- `output-dac.png`, `output-permission.png`, `output-replug.png`, `output-micoff.png`: USB DAC names the DAC, its sub the notes `no permission`, `replug the dac` or `microphone off`, no sub with no note; a tap while the DAC asks runs Android's USB permission ask again",
            "- `output-dsd.png`, `dop-warning.png`: DSD OUTPUT `dop` or `pcm` with `DoP skips EQ, crossfeed, tube, width`; the first `dop` pick on a DAC opens the `dsd output` dialog, its last line `tap here to send dsd` sends DSD, back keeps PCM",
            "- `output-sheet.png`: the OUTPUT value sheet; a `usb direct` pick runs Android's asks first and changes the mode only after a grant",
            "- `effects.png`, `vs1-*.png`: CORRECTION EQ first, `off` or its preset, `headphone correction before EQ` under it, its title and value block two lines tall, a tap opens the correction eq page; EQ `off` while EQ is off, else `off`, `custom`, the preset's name or `<name> (missing)`, a tap opens the eq page; CROSSFEED `blends left and right`, TUBE `adds tube harmonics`; STEREO WIDTH `widens or narrows stereo`; REPLAYGAIN `plays at the ReplayGain tag level`; CROSSFADE `off`, `1 s`, `2 s`, `3 s`, `5 s`, its sheet high to low",
            "- `system-scrobble.png`, `system-signin.png`, `lastfm.png`: LAST.FM (with an app key) and LISTENBRAINZ, each `off`, the user or `sign in`, its note as the sub; the sheet `off`, `on`, then `sign in` or `sign out` with the user",
            "- `madeup.png`: the MADE UP LIBRARY sheet; `off` keeps the set and takes the player's library, `main` or `huge` the made up one; each pick restarts the player once",
            "- `folders.png`: the `library folders` sheet, each folder by its name as a line, `<name> (not present)` when it cannot be read, then `folders starting with . are left out` as a line (funeOS shows it after the root), then `add folder` and, with a folder, `remove folder`",
            "- `folders-remove.png`: `remove folder` opens the `remove folder` sheet, each folder named as its line shows; a pick asks `remove folder?`; funeOS has no removal, unpaired",
            "- `folders-remove-many.png`: the `remove folder` sheet with the eight folders, one long name, one not present; it has no pins, so its rows scroll; unpaired",
            "- `folders-many.png`: eight folders, one long name wrapped, one not present; past the sheet's frame the title and the first folder lines go above it with no scroll, `add folder` stays shown and focused; unpaired",
            "- `remove.png`: a pick in the `remove folder` sheet asks `remove folder?` with `remove` and `keep`",
            "- `rescan-page.png`: a RESCAN LIBRARY tap opens the `library` page, `scanning`, the busy dots under it and the song count found so far; back, an edge swipe or a header tap leave the scan running, its end returns to Settings, a failed scan toasts `scan failed`; no funeOS shot of this page in the set, unpaired",
            "- `rebuild-confirm.png`: a held RESCAN LIBRARY asks `read every file again?` with `rebuild` and `cancel`, the focus on `cancel`; `rebuild` reads every file's tags again and opens the rescan page, `cancel` or back asks nothing; with a folder not present the hold toasts `folder not present` over its name and asks nothing; no funeOS shot of this dialog in the set, unpaired",
            "- `about-playing.png`, `about-idle.png`, `about-card-short.png`: the `about` sheet with `funeplayer <version>`, `seilent`, `card` with `<free> free of <total>` (`<free> free` where that does not fit, none without a card), read every second while the sheet is up, the output line while music plays, then `donate`",
            "- `vs1-playthrough.png`, `playlist-sheet.png`, `playlist-loading.png`: PLAY THROUGH after RESCAN LIBRARY, `off`, `folders`, `albums`, `playlist` or `library`, with `what plays when the queue ends`; at the queue end `folders` adds the next folder, `albums` the next album, `library` every song once, `playlist` the list picked in the `playlist` sheet (favorites first, then the playlists, `loading` while they are read, the mark on the list in use); no r1 or a105 shot of these sheets in the set, unpaired",
            "- `focus-resume.png`, `vs1-resume.png`: RESUME after PLAY THROUGH, `off`, `track` or `position`, with `restores the queue at power on`; at the first start of the player after the phone starts, `position` comes back where it paused, `track` at the start of the same song, `off` with an empty queue and only repeat and shuffle kept; any other restart of the player comes back where it paused; no r1 or a105 shot of the RESUME sheet in the set, unpaired",
            "- `power.png`, `sleep-sheet.png`, `sleep-sheet-running.png`: the power pivot with SLEEP TIMER, `off` or `<n> min left`, no sub, then ON WHILE CHARGING (`off`, `any`, `ac`, `wireless`, and `dock` from Android 13, `keeps the screen on while plugged in`) and ON WHILE PLAYING (`off`, `on`, `keeps now playing and lyrics on while music plays`); its sheet lists `120 min` down to `15 min`, then `off`, with `<n> min left` above the steps while it runs, the focus on the nearest step (a tie on the lower) and the mark only on an exact step; a step starts the timer from now, `off` stops it; at its end the music pauses; no r1 or a105 shot of this pivot or sheet in the set, unpaired",
            "- `navbar-library.png`, `navbar-effects.png`: the library and effects pivots with Android's 3 buttons, the rows ending at the bar top",
            "- `navbar-screens.png`, `navbar-screens-lock.png`: the screens pivot on a 3 button window, NAV BAR `on`, then GESTURES last with the rows ending at the bar top, then `off` (with LOCKSCREEN `on`), where the page is laid out to the window bottom once its sheet has closed; `on` by default, `off` or `on`, no sub; off hides Android's 3 buttons on every page, transient by a swipe from the bottom; gesture navigation shows no NAV BAR or GESTURES row and keeps its handle; review only, unpaired",
            "- tiles: R1, A105 and the 1080 x 2160 phone page base; the funeOS shot of the same state sits beside each when the run has `$REF_ENV` (its ACCENT and BACKGROUND in its caption, its own rows)",
            "- unpaired, no regions",
        ))
    }

    companion object {
        private val LISTS = listOf(Row(7, Kind.Playlist, "night drive", "", null), Row(9, Kind.Playlist, "rainy morning", "", null), Row(11, Kind.Playlist, "focus", "", null))
        private val CREDITS = listOf(
            SettingsCredit("aiko", "Card Aiko", ""),
            SettingsCredit("Utada Hikaru", "Jane Doe, CC BY 4.0", "https://commons.wikimedia.org/wiki/File:Hikaru_Utada.jpg"),
            SettingsCredit("Radiohead", "Photograph by a long named contributor, CC BY-SA 4.0", "https://commons.wikimedia.org/wiki/File:Radiohead.jpg"),
        )
        private val PICKS = listOf(
            SettingsPick("Utada Hikaru", "gallery", "name:utada hikaru", 4, "image", false),
            SettingsPick("Ado", "deezer", "name:ado", 3, "image", false),
            SettingsPick("Radiohead", "link broken", "name:radiohead", 2, "image", true),
            SettingsPick("aiko", "no image", "name:aiko", 1, "none", false),
        )
        private val SOURCES = listOf(
            SettingsSource("deezer", "deezer", false),
            SettingsSource("commons", "commons", true, use = SettingsUse(2, 700_000)),
            SettingsSource("fanarttv", "fanart.tv", true, false),
            SettingsSource("youtube", "youtube", true),
        )
        private val KEYED = SOURCES.map { if (it.key == false) it.copy(key = true) else it }
        private val BLOCKS = listOf(
            SettingsBlock("Utada Hikaru", "commons", "name:utada hikaru", 7, false),
            SettingsBlock("Radiohead", "youtube", "name:radiohead", 6, false),
            SettingsBlock("Ado", "wrong artist", "name:ado", 5, true),
        )
        private val CACHE = SettingsUse(3, 1_500_000)
        private val REF_LOOK = Look(black = false)
        private const val FOLDER = "settings/page"
        private const val SETTINGS = "settings"
        private const val REF_ENV = "FUNEOS_REF"
        private const val NAV_REF = "navbar-settings"
        private const val NAV_NOTE = "NAV BAR ON with Android's 3 buttons: the rows end at the bar top"
        private const val NAV_ON_NOTE = "the screens pivot with Android's 3 buttons and NAV BAR `on`: NAV BAR, then GESTURES last, the rows end at the bar top"
        private const val NAV_OFF_NOTE = "the screens pivot with Android's 3 buttons and NAV BAR `off`: the bar hidden, the page laid out to the window bottom"
        private const val RESCAN_NOTE = "the rescan page 500 ms in with 1234 songs found"
        private const val RESCAN_FOUND = 1234
        private const val RESCAN_AT = 500L
        private const val VERSION = "0.1.0"
        private const val LIB = "library"
        private const val SYS = "system"
        private const val SCR = "screens"
        private const val DIS = "display"
        private const val HUE = 120
        private const val OUT = "output"
        private const val EFF = "effects"
        private const val POW = "power"
        private const val WIDTH_OFF = 100
        private const val NOW = 1000L
        private const val TOAST_AT = 500L
        private const val LONG_ARTISTS = "Utada Hikaru, Kenshi Yonezu, King Gnu, Radwimps, Yorushika"
        private val LONG_NAMES = LONG_ARTISTS.split(", ")
        private const val OUT_RATE = 44100
        private const val OUT_BITS = 24
        private val CARD = CardSpace(20480, 29696)
        private val MANY = listOf(
            "Music", "Albums", "Soundtracks", "Live", "Singles", "Jazz", "Classical and Film Scores From The Old Card Archive",
        ).map { SettingsFolder("content://a/tree/primary%3A${it.replace(" ", "%20")}", it, true) } +
            SettingsFolder("content://a/tree/ABCD-1234%3AVinyl", "Vinyl", false)
    }
}
