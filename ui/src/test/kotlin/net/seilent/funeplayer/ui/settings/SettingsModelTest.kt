package net.seilent.funeplayer.ui.settings

import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Accent
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.motion.Curves
import net.seilent.funekit.kit.stack.PageKind
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.PlayPrefs
import net.seilent.funekit.api.PlayThrough
import net.seilent.funekit.api.ResumeMode
import net.seilent.funekit.api.Row
import net.seilent.funekit.api.ScrobbleService
import net.seilent.funekit.api.ScrobbleView
import net.seilent.funekit.api.engine.Crossfeed
import net.seilent.funekit.api.engine.EqCurve
import net.seilent.funekit.api.engine.EqView
import net.seilent.funekit.api.engine.Format
import net.seilent.funekit.api.engine.Output
import net.seilent.funekit.api.engine.Outputs
import net.seilent.funekit.api.engine.ReplayGain
import net.seilent.funekit.api.engine.Sound
import net.seilent.funekit.api.engine.Tube
import net.seilent.funekit.screens.saver.KeepCharge
import net.seilent.funekit.screens.saver.SaverMode
import net.seilent.funekit.screens.settings.AimKind
import net.seilent.funekit.screens.settings.SETTINGS
import net.seilent.funekit.screens.settings.SettingKind
import net.seilent.funekit.screens.settings.SettingsId
import net.seilent.funekit.screens.settings.SettingsModel
import net.seilent.funekit.screens.settings.clampFocusToView
import net.seilent.funekit.screens.settings.settingsLift
import net.seilent.funekit.screens.settings.valueSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsModelTest {
    private val a = SettingsFolder("content://a/tree/primary%3AMusic", "Music", true)
    private val b = SettingsFolder("content://a/tree/ABCD-1234%3ASongs", "Songs", false)
    private val full = SettingsInfo(listOf(a, b), false, 1293, "0.1.0", homeHeld = true, homeOffered = true, madeUp = MADE_OFF)

    private fun keys(info: SettingsInfo, pivot: String) = settingRows(info).first { it.name == pivot }.rows.map { SettingKey.valueOf(it.key) }

    private fun value(info: SettingsInfo, k: SettingKey) = settingRows(info).flatMap { it.rows }.first { it.key == k.name }.value

    private fun shows(info: SettingsInfo, k: SettingKey) = settingRows(info).flatMap { it.rows }.first { it.key == k.name }.shows

    @Test
    fun thePageShowsItsPivotsInFuneOsOrder() {
        assertEquals(listOf(OUTPUT, LIBRARY, DISPLAY, SCREENS, POWER, SYSTEM), settingRows(full).map { it.name })
        assertEquals(listOf(SettingKey.SampleRate), keys(full, OUTPUT))
        assertEquals(listOf(SettingKey.Folders, SettingKey.Rescan), keys(full, LIBRARY))
        assertEquals(listOf(SettingKey.Background, SettingKey.Accent, SettingKey.Clock, SettingKey.BatteryPercent, SettingKey.StatusVolume), keys(full, DISPLAY))
        assertEquals(listOf(SettingKey.Saver, SettingKey.SaverBlur, SettingKey.Quickplay, SettingKey.ArtistPhoto, SettingKey.ArtCredits), keys(full, SCREENS))
        assertEquals(listOf(SettingKey.OnWhileCharging, SettingKey.OnWhilePlaying), keys(full, POWER))
        assertEquals(
            listOf(SettingKey.DefaultHome, SettingKey.ListenBrainz, SettingKey.LyricsOnline, SettingKey.MadeUp, SettingKey.About),
            keys(full, SYSTEM),
        )
        assertEquals(listOf(OUTPUT, EFFECTS, LIBRARY, DISPLAY, SCREENS, POWER, SYSTEM), settingRows(full.copy(sound = SOUND)).map { it.name })
    }

    @Test
    fun theDisplayAndScreensRowsReadTheLookInFuneOsWords() {
        val off = full.copy(look = Look())
        assertEquals("accent", row(off, SettingKey.Accent).title)
        assertEquals("clock", row(off, SettingKey.Clock).title)
        assertEquals("24h", value(off, SettingKey.Clock))
        assertEquals(listOf("24h", "12h", "off"), row(off, SettingKey.Clock).values)
        assertEquals("battery percent", row(off, SettingKey.BatteryPercent).title)
        assertEquals("off", value(off, SettingKey.BatteryPercent))
        assertEquals("status volume", row(off, SettingKey.StatusVolume).title)
        assertEquals("off", value(off, SettingKey.StatusVolume))
        val qp = row(off, SettingKey.Quickplay)
        assertEquals("quickplay", qp.title)
        assertEquals("on", qp.value)
        assertEquals("the tile panel left of home", qp.sub)
        assertEquals(listOf("off", "on"), qp.values)
        for (k in listOf(SettingKey.Clock, SettingKey.BatteryPercent, SettingKey.StatusVolume, SettingKey.Quickplay)) {
            assertEquals(SettingKind.Choice, row(off, k).kind)
            assertNull(actOf(row(off, k)))
        }
        assertNull(row(off, SettingKey.Clock).sub)
        val on = full.copy(look = Look(clock = Clock.H12, percent = true, volume = true, quickplay = false))
        assertEquals("12h", value(on, SettingKey.Clock))
        assertEquals(1, row(on, SettingKey.Clock).at)
        assertEquals("on", value(on, SettingKey.BatteryPercent))
        assertEquals("on", value(on, SettingKey.StatusVolume))
        assertEquals("off", value(on, SettingKey.Quickplay))
        assertEquals(0, row(on, SettingKey.Quickplay).at)
        assertEquals("off", value(full.copy(look = Look(clock = Clock.Off)), SettingKey.Clock))
    }

    @Test
    fun accentIsARangeRowWithASwatchOffThenEveryHue() {
        val hues = (0 until Tok.accent_hueCount.toInt()).map { it * Tok.accent_hueStep.toInt() }
        val off = row(full, SettingKey.Accent)
        assertEquals(SettingKind.Range, off.kind)
        assertEquals("", off.value)
        assertNull(off.sub)
        assertEquals(listOf("off") + hues.map { it.toString() }, off.words)
        assertEquals(off.words, off.values)
        assertEquals(hues.size + 1, off.words.size)
        assertEquals(Ink.white, off.swatch)
        assertEquals(listOf(Ink.white) + hues.map { Accent.forHue(it) }, off.swatches)
        assertEquals(0, off.at)
        assertEquals(0, off.focus)
        assertTrue(off.editable)
        val on = row(full.copy(look = Look(accentHue = HUE, accentOff = false)), SettingKey.Accent)
        assertEquals(Accent.forHue(HUE), on.swatch)
        assertEquals(on.words.indexOf(HUE.toString()), on.at)
        assertEquals(on.at, on.focus)
        assertEquals("a kept hue under OFF marks off", 0, row(full.copy(look = Look(accentHue = HUE, accentOff = true)), SettingKey.Accent).at)
        val sh = valueSheet(on)
        assertEquals("accent", sh.title)
        assertEquals(on.swatches, sh.swatches)
        assertEquals(on.at, sh.mark)
    }

    @Test
    fun theDisplayPivotStartsWithBackgroundBlackAndAPickWritesGray() {
        val r = settingRows(full).first { it.name == DISPLAY }.rows.first()
        assertEquals(SettingKey.Background.name, r.key)
        assertEquals("background", r.title)
        assertEquals("black", r.value)
        assertEquals(1, r.at)
        assertNull(r.sub)
        assertEquals(listOf("gray", "black"), r.words)
        assertEquals(SettingKind.Choice, r.kind)
        assertNull(actOf(r))
        assertEquals("gray", value(full.copy(look = Look(black = false)), SettingKey.Background))
        r.values.forEachIndexed { i, w -> assertEquals(w, i, pickOf(SettingKey.Background, w)) }
        assertEquals(mapOf(Look.BACKGROUND to "gray"), lookPick(SettingKey.Background, 0))
        assertEquals(mapOf(Look.BACKGROUND to "black"), lookPick(SettingKey.Background, 1))
        assertEquals("background", Look.BACKGROUND)
    }

    @Test
    fun everyWordOfTheFiveRowsPicksItsIndex() {
        for (k in listOf(SettingKey.Accent, SettingKey.Clock, SettingKey.BatteryPercent, SettingKey.StatusVolume, SettingKey.Quickplay)) {
            val r = row(full, k)
            r.values.forEachIndexed { i, w -> assertEquals("$k $w", i, pickOf(k, w)) }
        }
        assertNull(pickOf(SettingKey.Accent, "355"))
        assertNull(pickOf(SettingKey.Clock, "7h"))
        assertNull(pickOf(SettingKey.Quickplay, "yes"))
    }

    @Test
    fun lockscreenIsAnOffOnChoiceAfterSaverOnScreensWithNoSubShownOnlyWithTheLockRow() {
        assertFalse(has(full, SettingKey.ScreenLock))
        val shown = full.copy(lockRow = true)
        assertEquals(listOf(SettingKey.Saver, SettingKey.ScreenLock, SettingKey.SaverBlur, SettingKey.Quickplay, SettingKey.ArtistPhoto, SettingKey.ArtCredits), keys(shown, SCREENS))
        val r = row(shown, SettingKey.ScreenLock)
        assertEquals("lockscreen", r.title)
        assertEquals("off", r.value)
        assertEquals(0, r.at)
        assertNull(r.sub)
        assertEquals(listOf("off", "on"), r.values)
        assertEquals(SettingKind.Choice, r.kind)
        assertNull(actOf(r))
        assertEquals("on", value(shown.copy(look = Look(lock = true)), SettingKey.ScreenLock))
        r.values.forEachIndexed { i, w -> assertEquals(w, i, pickOf(SettingKey.ScreenLock, w)) }
        assertNull(pickOf(SettingKey.ScreenLock, "yes"))
        assertEquals(mapOf(Look.SCREEN_LOCK to "off"), lookPick(SettingKey.ScreenLock, 0))
        assertEquals(mapOf(Look.SCREEN_LOCK to "on"), lookPick(SettingKey.ScreenLock, 1))
    }

    @Test
    fun saverBlurIsAnOffOnChoiceAfterTheLockscreenRowWithItsSub() {
        assertEquals("SAVER BLUR follows SAVER on screens", listOf(SettingKey.Saver, SettingKey.SaverBlur, SettingKey.Quickplay, SettingKey.ArtistPhoto, SettingKey.ArtCredits), keys(full, SCREENS))
        assertEquals("with the lock row SAVER BLUR follows LOCKSCREEN", listOf(SettingKey.Saver, SettingKey.ScreenLock, SettingKey.SaverBlur, SettingKey.Quickplay, SettingKey.ArtistPhoto, SettingKey.ArtCredits), keys(full.copy(lockRow = true), SCREENS))
        val r = row(full, SettingKey.SaverBlur)
        assertEquals("the row's title", "saver blur", r.title)
        assertEquals("off by default", "off", r.value)
        assertEquals("the off word is first", 0, r.at)
        assertEquals("the row's sub", "blurs the photo behind the saver", r.sub)
        assertEquals("its words", listOf("off", "on"), r.values)
        assertEquals("an off and on choice", SettingKind.Choice, r.kind)
        assertNull("a pick opens no act", actOf(r))
        assertEquals("on reads on", "on", value(full.copy(look = Look(saverBlur = true)), SettingKey.SaverBlur))
    }

    @Test
    fun theSaverBlurKeyReadsOnAndOffAndDefaultsOff() {
        assertEquals("the stored key", "saverBlur", Look.SAVER_BLUR)
        assertEquals("no stored word reads off", false, Look.of(emptyMap()).saverBlur)
        assertEquals("on reads on", true, Look.of(mapOf(Look.SAVER_BLUR to "on")).saverBlur)
        assertEquals("off reads off", false, Look.of(mapOf(Look.SAVER_BLUR to "off")).saverBlur)
        assertEquals("another word reads off", false, Look.of(mapOf(Look.SAVER_BLUR to "yes")).saverBlur)
    }

    @Test
    fun aSaverBlurPickWritesItsKey() {
        val r = row(full, SettingKey.SaverBlur)
        r.values.forEachIndexed { i, w -> assertEquals(w, i, pickOf(SettingKey.SaverBlur, w)) }
        assertNull("another word picks nothing", pickOf(SettingKey.SaverBlur, "yes"))
        assertEquals("the off pick writes saverBlur=off", mapOf(Look.SAVER_BLUR to "off"), lookPick(SettingKey.SaverBlur, 0))
        assertEquals("the on pick writes saverBlur=on", mapOf(Look.SAVER_BLUR to "on"), lookPick(SettingKey.SaverBlur, 1))
    }

    @Test
    fun artistPhotoIsAnOffOnChoiceDrawnBehindNowPlaying() {
        val off = settingRows(full).first { it.name == SCREENS }.rows.first { it.key == SettingKey.ArtistPhoto.name }
        assertEquals("artist photo", off.title)
        assertEquals("off", off.value)
        assertEquals("drawn behind now playing", off.sub)
        assertEquals(listOf("off", "on"), off.values)
        assertEquals(listOf("off", "on"), off.words)
        assertEquals(0, off.at)
        val on = settingRows(full.copy(photo = true)).first { it.name == SCREENS }.rows.first { it.key == SettingKey.ArtistPhoto.name }
        assertEquals("on", on.value)
        assertEquals(1, on.at)
        assertEquals(0, pickOf(SettingKey.ArtistPhoto, "off"))
        assertEquals(1, pickOf(SettingKey.ArtistPhoto, "on"))
    }

    @Test
    fun artCreditsIsAnActionAfterArtistPhotoThatOpensTheCredits() {
        val row = settingRows(full).first { it.name == SCREENS }.rows.last()
        assertEquals(SettingKey.ArtCredits.name, row.key)
        assertEquals("art credits", row.title)
        assertEquals("", row.value)
        assertEquals(SettingKind.Action, row.kind)
        assertEquals(SettingsAct.Credits, actOf(row))
    }

    @Test
    fun theCreditsSheetActsOnlyForHttpsPagesAndSaysNoCreditsWhenEmpty() {
        val page = "https://commons.wikimedia.org/wiki/File:A.jpg"
        val sh = creditsSheet(
            listOf(SettingsCredit("A", "Jane Doe, CC BY 4.0", page), SettingsCredit("B", "Card B", ""), SettingsCredit("C", "x", "http://example.org/c")),
        )
        assertEquals("art credits", sh.title)
        assertEquals(listOf("A", "B", "C"), sh.items)
        assertEquals(listOf("Jane Doe, CC BY 4.0", "Card B", "x"), sh.values)
        assertEquals(listOf(true, true, true), sh.mixed)
        assertEquals(listOf(SettingsAct.Page(page), SettingsAct.Line, SettingsAct.Line), sh.acts)
        assertEquals(0, sh.lead)
        assertFalse(sh.readOnly)
        val none = creditsSheet(emptyList())
        assertEquals(listOf("no credits"), none.items)
        assertTrue(none.readOnly)
    }

    @Test
    fun theHeldPhotoSheetLeadsWithItsSourceAndCreditThenOpensTheCredits() {
        val sh = photoSheet("Utada Hikaru", "commons", "Jane Doe")
        assertEquals("Utada Hikaru", sh.title)
        assertEquals(listOf("commons, Jane Doe", "art credits"), sh.items)
        assertEquals(listOf(null, SettingsAct.Credits), sh.acts)
        assertEquals(1, sh.lead)
        assertEquals(listOf(true, false), sh.mixed)
        assertEquals(listOf("commons", "art credits"), photoSheet("A", "commons", "").items)
        val bare = photoSheet("A", "", "Jane Doe")
        assertEquals(listOf("art credits"), bare.items)
        assertEquals(0, bare.lead)
    }

    @Test
    fun theArtistPhotoSheetsKeepTheArtistsCase() {
        val why = "(funeOS player/ui/app.cpp App::long_press :17063, App::open_artists :16332, v0.4.5)"
        assertTrue("the held photo sheet $why", photoSheet("Utada Hikaru", "commons", "Jane Doe").mixedTitle)
        assertTrue("a held photo sheet with no source", photoSheet("Utada Hikaru", "", "").mixedTitle)
        assertTrue("the held sheet with no photo", noPhotoSheet("Ado, Eve").mixedTitle)
        assertTrue("the artists of pick image", artistsSheet("Ado, Eve", listOf("Ado", "Eve")).mixedTitle)
        assertFalse("a settings sheet stays lower", creditsSheet(emptyList()).mixedTitle)
        assertFalse("the blocked list stays lower", blockedSheet(emptyList()).mixedTitle)
    }

    @Test
    fun noSourceRowsWhileArtistPhotoIsOff() {
        val off = full.copy(photoSources = PHOTO_SOURCES, blocked = 2, cache = SettingsUse(3, 1_500_000))
        assertEquals("no source rows while artist photo is off", listOf(SettingKey.Saver, SettingKey.SaverBlur, SettingKey.Quickplay, SettingKey.ArtistPhoto, SettingKey.ArtCredits), keys(off, SCREENS))
        val on = off.copy(photo = true)
        assertEquals(
            listOf(
                SettingKey.Saver, SettingKey.SaverBlur, SettingKey.Quickplay, SettingKey.ArtistPhoto, SettingKey.PhotoDeezer, SettingKey.PhotoCommons, SettingKey.PhotoFanartTv,
                SettingKey.ArtBlocked, SettingKey.ArtCredits, SettingKey.ClearCache,
            ),
            keys(on, SCREENS),
        )
        assertEquals(listOf("deezer", "commons", "fanart.tv"), listOf(SettingKey.PhotoDeezer, SettingKey.PhotoCommons, SettingKey.PhotoFanartTv).map { row(on, it).title })
        assertEquals(listOf("off", "on", "no key"), listOf(SettingKey.PhotoDeezer, SettingKey.PhotoCommons, SettingKey.PhotoFanartTv).map { value(on, it) })
        assertEquals(SettingsAct.Source("commons"), actOf(row(on, SettingKey.PhotoCommons)))
        assertEquals("1.5 mb", value(on, SettingKey.ClearCache))
        assertEquals(SettingsAct.ClearAsk(null), actOf(row(on, SettingKey.ClearCache)))
        assertEquals("", value(on.copy(cache = null), SettingKey.ClearCache))
    }

    @Test
    fun aYouTubeSourceGivesItsRowAfterFanartTvsWithTheSourceSheet() {
        val on = full.copy(photo = true, photoSources = PHOTO_SOURCES + SettingsSource("youtube", "youtube", true))
        assertEquals(
            "a youtube source gives its row after fanart.tv's",
            listOf(SettingKey.PhotoDeezer, SettingKey.PhotoCommons, SettingKey.PhotoFanartTv, SettingKey.PhotoYouTube),
            keys(on, SCREENS).filter { it.name.startsWith("Photo") },
        )
        assertEquals("youtube", row(on, SettingKey.PhotoYouTube).title)
        assertEquals("on", value(on, SettingKey.PhotoYouTube))
        assertEquals(SettingsAct.Source("youtube"), actOf(row(on, SettingKey.PhotoYouTube)))
        val sheet = sourceSheet(on.photoSources[3], 3, 4)
        assertEquals("youtube", sheet.title)
        assertEquals(listOf("off", "on", "move up"), sheet.items)
    }

    @Test
    fun theBlockedRowShowsOnlyWithEntries() {
        val on = full.copy(photo = true, photoSources = PHOTO_SOURCES)
        assertFalse("no blocked row with nothing blocked", has(on, SettingKey.ArtBlocked))
        val r = row(on.copy(blocked = 2), SettingKey.ArtBlocked)
        assertEquals("blocked", r.title)
        assertEquals("2", r.value)
        assertEquals(SettingsAct.Blocked, actOf(r))
    }

    @Test
    fun thePhotoSheetTakesFuneOsVerbOrder() {
        val sh = photoSheet("Utada Hikaru", "commons", "Jane Doe", block = true, wrong = true)
        assertEquals(listOf("commons, Jane Doe", "block image", "wrong artist", "art credits"), sh.items)
        assertEquals(listOf(null, SettingsAct.Block(false), SettingsAct.Block(true), SettingsAct.Credits), sh.acts)
        assertEquals(1, sh.lead)
        assertEquals(listOf(true, false, false, false), sh.mixed)
        assertEquals(listOf("block image", "art credits"), photoSheet("A", "", "", block = true).items)
        assertEquals(listOf("commons", "art credits"), photoSheet("A", "commons", "", wrong = true).items)
        val picked = photoSheet("Utada Hikaru", "commons", "Jane Doe", block = true, wrong = true, pick = true, picked = true)
        assertEquals(listOf("commons, Jane Doe", "block image", "wrong artist", "pick image", "undo pick", "art credits"), picked.items)
        assertEquals(listOf(null, SettingsAct.Block(false), SettingsAct.Block(true), SettingsAct.PickImage, SettingsAct.UndoPick, SettingsAct.Credits), picked.acts)
        assertEquals(listOf("pick image", "art credits"), photoSheet("A", "", "", pick = true).items)
        assertEquals(listOf("art credits"), photoSheet("A", "", "", picked = true).items)
    }

    @Test
    fun thePickedRowShowsOnlyWithEntriesBeforeBlocked() {
        val on = full.copy(photo = true, photoSources = PHOTO_SOURCES)
        assertFalse("no picked row with nothing picked", has(on, SettingKey.ArtPicked))
        val both = on.copy(picked = 3, blocked = 2)
        val r = row(both, SettingKey.ArtPicked)
        assertEquals("picked", r.title)
        assertEquals("3", r.value)
        assertEquals(SettingsAct.Picked, actOf(r))
        val k = keys(both, SCREENS)
        assertEquals(k.indexOf(SettingKey.ArtBlocked) - 1, k.indexOf(SettingKey.ArtPicked))
    }

    @Test
    fun thePickSheetsTakeFuneCompsVerbs() {
        val none = noPhotoSheet("Ado, Eve")
        assertEquals("Ado, Eve", none.title)
        assertEquals(listOf("pick image"), none.items)
        assertEquals(listOf(SettingsAct.PickImage), none.acts)
        val artists = artistsSheet("Ado, Eve", listOf("Ado", "Eve"))
        assertEquals(listOf("Ado", "Eve"), artists.items)
        assertEquals(listOf(SettingsAct.PickArtist(0), SettingsAct.PickArtist(1)), artists.acts)
        assertEquals(listOf(true, true), artists.mixed)
        val pick = pickSheet("Ado")
        assertEquals("Ado", pick.title)
        assertEquals(listOf("paste link", "browse", "from gallery"), pick.items)
        assertEquals(listOf(SettingsAct.PasteLink, SettingsAct.BrowseArt, SettingsAct.GalleryArt), pick.acts)
        val loading = loadingSheet("Ado")
        assertEquals(listOf("loading", "cancel"), loading.items)
        assertEquals(listOf(null, SettingsAct.CancelPick), loading.acts)
        assertEquals(1, loading.lead)
        val fine = SettingsPick("Ado", "deezer", "name:ado", 5, "image", false)
        val broken = SettingsPick("Eve", "link broken", "name:eve", 6, "image", true)
        val list = pickedSheet(listOf(fine, broken))
        assertEquals("picked", list.title)
        assertEquals(listOf("Ado", "Eve"), list.items)
        assertEquals(listOf("deezer", "link broken"), list.values)
        assertEquals(listOf(SettingsAct.AskPicked(fine), SettingsAct.AskPicked(broken)), list.acts)
        assertEquals(listOf("no picked images"), pickedSheet(emptyList()).items)
        assertTrue(pickedSheet(emptyList()).readOnly)
        assertEquals(listOf("undo pick"), pickedRowSheet(fine).items)
        assertEquals(listOf(SettingsAct.UndoRow(broken), SettingsAct.TryAgain(broken)), pickedRowSheet(broken).acts)
        assertEquals(listOf("undo pick", "try again"), pickedRowSheet(broken).items)
    }

    @Test
    fun aSourceSheetSwitchesMovesClearsAndShowsItsKey() {
        val commons = PHOTO_SOURCES[1]
        val first = sourceSheet(PHOTO_SOURCES[0], 0, 3)
        assertEquals("deezer", first.title)
        assertEquals(listOf("off", "on", "move down"), first.items)
        assertEquals(0, first.mark)
        val mid = sourceSheet(commons, 1, 3)
        assertEquals(listOf("off", "on", "move up", "move down", "clear photos"), mid.items)
        assertEquals(
            listOf(SettingsAct.SourceOn("commons", false), SettingsAct.SourceOn("commons", true), SettingsAct.MoveSource("commons", -1), SettingsAct.MoveSource("commons", 1), SettingsAct.ClearAsk("commons")),
            mid.acts,
        )
        assertEquals(1, mid.mark)
        val fanart = sourceSheet(PHOTO_SOURCES[2], 2, 3)
        assertEquals(listOf("off", "on", "move up", "key"), fanart.items)
        assertEquals("not set", fanart.values.last())
        assertEquals(SettingsAct.AskKey("fanart.tv key"), fanart.acts.last())
        val keyed = sourceSheet(PHOTO_SOURCES[2].copy(key = true), 2, 3)
        assertEquals("a set key takes clear key", listOf("off", "on", "move up", "key", "clear key"), keyed.items)
        assertEquals("set", keyed.values[3])
        assertEquals(SettingsAct.ClearKey, keyed.acts.last())
        val clear = clearSheet(commons, commons.use)
        assertEquals("clear commons?", clear.title)
        assertEquals(listOf("2 photos, 0.7 mb", "clear photos", "keep photos"), clear.items)
        assertEquals(listOf(null, SettingsAct.Clear("commons"), null), clear.acts)
        assertEquals(2, clear.focus)
        assertEquals(listOf("no photos", "keep cache"), clearSheet(null, SettingsUse(0, 0)).items)
        assertEquals(listOf("1 photo, 2.0 mb", "clear cache", "keep cache"), clearSheet(null, SettingsUse(1, 2_000_000)).items)
        assertEquals(SettingsAct.Clear(null), clearSheet(null, SettingsUse(1, 2_000_000)).acts[1])
        val row = SettingsBlock("Ado", "wrong artist", "name:ado", 5, true)
        val blocked = blockedSheet(listOf(row))
        assertEquals(listOf("Ado"), blocked.items)
        assertEquals(listOf("wrong artist"), blocked.values)
        assertEquals(listOf(SettingsAct.AskUnblock(row)), blocked.acts)
        assertEquals(listOf(SettingsAct.Unblock(row)), unblockSheet(row).acts)
        assertEquals(listOf("no blocked images"), blockedSheet(emptyList()).items)
    }

    @Test
    fun aBuildWithNoSwitchShowsNoMadeUpLibraryRow() {
        assertFalse(SettingKey.MadeUp in keys(full.copy(madeUp = null), SYSTEM))
        assertFalse(settingRows(full).flatMap { it.rows }.any { it.title == "debug" })
    }

    @Test
    fun aBuildThatCannotBeHomeShowsNoDefaultHomeRow() {
        assertFalse(SettingKey.DefaultHome in keys(full.copy(homeOffered = false), SYSTEM))
    }

    @Test
    fun theAboutSheetEndsInDonate() {
        val with = aboutSheet(full)
        assertEquals(listOf("funeplayer 0.1.0", "seilent", "donate"), with.items)
        assertEquals(SettingsAct.Donate, with.acts.last())
        assertEquals(2, with.lead)
        val playing = aboutSheet(full.copy(output = Format(44100, 16, 2)))
        assertEquals(listOf("funeplayer 0.1.0", "seilent", "output", "donate"), playing.items)
        assertEquals("44100 S16_LE", playing.values[2])
        assertEquals("96000 S24_LE", aboutSheet(full.copy(output = Format(96000, 24, 2))).values[2])
        assertEquals("192000 S32_LE", aboutSheet(full.copy(output = Format(192000, 32, 2))).values[2])
    }

    @Test
    fun theCardSizeWordReadsDecimalMbUnder1000ElseTenthsOfAGb() {
        assertEquals("12 mb", cardSizeWord(11))
        assertEquals("999 mb", cardSizeWord(953))
        assertEquals("1.0 gb", cardSizeWord(954))
        assertEquals("21.5 gb", cardSizeWord(20480))
        assertEquals("31.1 gb", cardSizeWord(29696))
    }

    @Test
    fun theAboutSheetShowsTheCardsFreeAndTotalSpaceBeforeTheOutput() {
        val card = full.copy(output = Format(44100, 16, 2), card = CardSpace(20480, 29696))
        val sh = aboutSheet(card)
        assertEquals(listOf("funeplayer 0.1.0", "seilent", "card", "output", "donate"), sh.items)
        assertEquals(4, sh.lead)
        assertEquals(listOf("", "", "21.5 gb free of 31.1 gb", "44100 S16_LE", ""), sh.values)
        assertFalse(sh.mixed[2])
        var asked: Pair<String, String>? = null
        val short = aboutSheet(card) { t, v ->
            asked = t to v
            false
        }
        assertEquals("card" to "21.5 gb free of 31.1 gb", asked)
        assertEquals("21.5 gb free", short.values[2])
        assertEquals(listOf("funeplayer 0.1.0", "seilent", "output", "donate"), aboutSheet(card.copy(card = CardSpace(0, 0))).items)
        assertEquals(listOf("funeplayer 0.1.0", "seilent", "output", "donate"), aboutSheet(card.copy(card = null)).items)
    }

    @Test
    fun libraryFoldersShowsNoValueAndRescanReadsTheScan() {
        assertEquals("", value(full, SettingKey.Folders))
        assertEquals("", value(full.copy(folders = emptyList()), SettingKey.Folders))
        assertEquals("1293 songs", value(full, SettingKey.Rescan))
        assertEquals("1 song", value(full.copy(songs = 1), SettingKey.Rescan))
        assertEquals("scanning", value(full.copy(scanning = true), SettingKey.Rescan))
        assertEquals("", value(full.copy(songs = -1), SettingKey.Rescan))
        assertEquals("scanning", value(full.copy(songs = -1, scanning = true), SettingKey.Rescan))
        assertEquals("3 not read", value(full.copy(notRead = 3), SettingKey.Rescan))
        assertEquals("scanning", value(full.copy(notRead = 3, scanning = true), SettingKey.Rescan))
        assertEquals("3 not read", value(full.copy(notRead = 3, songs = -1), SettingKey.Rescan))
    }

    @Test
    fun theRescanRowMeasuresItsNotReadWord() {
        assertEquals(listOf("scanning", "3 not read"), shows(full.copy(notRead = 3), SettingKey.Rescan))
        assertEquals(listOf("scanning"), shows(full, SettingKey.Rescan))
    }

    @Test
    fun theFoldersSheetListsTheFoldersThenTheDotRuleAsLines() {
        val sh = foldersSheet(full)
        assertEquals(listOf("Music", "Songs (not present)", "folders starting with . are left out", "add folder", "remove folder"), sh.items)
        assertTrue(sh.values.all { it.isEmpty() })
        assertEquals("the folders and the note are lines, not focusable", 3, sh.lead)
        assertEquals(listOf(null, null, null, SettingsAct.AddFolder, SettingsAct.RemoveFolders), sh.acts)
        assertEquals(listOf(true, true, true, false, false), sh.mixed)
        val none = foldersSheet(full.copy(folders = emptyList()))
        assertEquals(listOf("folders starting with . are left out", "add folder"), none.items)
        assertEquals(1, none.lead)
        assertEquals(listOf(null, SettingsAct.AddFolder), none.acts)
    }

    @Test
    fun theRemoveFolderSheetNamesTheFoldersAsTheLinesDo() {
        val sh = removeFoldersSheet(full)
        assertEquals("remove folder", sh.title)
        assertEquals(listOf("Music", "Songs (not present)"), sh.items)
        assertEquals(0, sh.lead)
        assertEquals(listOf(SettingsAct.AskRemove(a), SettingsAct.AskRemove(b)), sh.acts)
        assertEquals(listOf(true, true), sh.mixed)
        val confirm = removeSheet(b)
        assertEquals("remove folder?", confirm.title)
        assertEquals(listOf("Songs", "remove", "keep"), confirm.items)
        assertEquals(listOf(null, SettingsAct.RemoveFolder(b.uri), null), confirm.acts)
    }

    private fun model(view: Int = VIEW): SettingsModel = SettingsModel(1L, SettingsId(SETTINGS)).also {
        it.pivots = settingRows(full)
        it.heightOf = { PITCH }
        it.view = view
        it.scale(1f)
        it.pivot = LIB
    }

    @Test
    fun aSettingsPageIsAHubFormPage() {
        assertEquals(PageKind.Hub, model().kind)
    }

    @Test
    fun eachPivotKeepsItsFocusAndScrollAcrossASwitchAndANewEntryStartsAtTheTop() {
        val m = model(SHORT)
        m.down(1, 0L)
        m.cancel(0L)
        m.afterScroll(26, 0L)
        assertTrue(m.switchTo(SYS, 10L))
        assertEquals(0, m.focusRow(SYS))
        assertEquals(0, m.pane.px)
        m.down(2, 20L)
        m.cancel(20L)
        m.afterScroll(70, 30L)
        m.switchTo(LIB, 40L)
        assertEquals(1, m.focusRow(LIB))
        assertEquals(26, m.pane.px)
        m.switchTo(SYS, 50L)
        assertEquals(2, m.focusRow(SYS))
        assertEquals(70, m.pane.px)
        val next = model(SHORT)
        assertEquals(LIB, next.pivot)
        assertEquals(0, next.focusRow(LIB))
        assertEquals(0, next.pane.px)
    }

    @Test
    fun theSpotsRoundTripThroughTheModelState() {
        val m = model(SHORT)
        m.down(1, 0L)
        m.afterScroll(26, 0L)
        m.switchTo(SYS, 10L)
        m.down(3, 20L)
        m.afterScroll(112, 30L)
        val back = SettingsModel(2L, SettingsId(SETTINGS)).also { it.pivots = settingRows(full) }
        back.restoreState(m.state())
        back.heightOf = { PITCH }
        back.view = SHORT
        back.scale(1f)
        assertEquals(SYS, back.pivot)
        assertEquals(1, back.focusRow(LIB))
        assertEquals(26, back.pane(LIB).px)
        assertEquals(3, back.focusRow(SYS))
        assertEquals(112, back.pane(SYS).px)
    }

    @Test
    fun aRestoreBeforeTheInfoFocusesTheSavedRowOnceTheRealRowsArrive() {
        val m = model(SHORT)
        m.switchTo(SYS, 10L)
        m.down(3, 20L)
        val saved = m.state()
        val back = SettingsModel(2L, SettingsId(SETTINGS))
        back.pivots = settingRows(SettingsInfo())
        back.heightOf = { PITCH }
        back.view = SHORT
        back.scale(1f)
        back.restoreState(saved)
        assertEquals("premise: the default info has no DEFAULT HOME and no MADE UP LIBRARY row, and has LISTENBRAINZ", 3, back.rows(SYS).size)
        back.pivots = settingRows(full)
        assertEquals(SYS, back.pivot)
        assertEquals(SettingKey.MadeUp.name, back.rows(SYS)[3].key)
        assertEquals(3, back.pane(SYS).focus.row)
        assertEquals(Tok.type_settingsItem_alpha, back.look(SYS, 3, LATER).title, EPS)
        assertEquals(Tok.type_settingsItem_alphaDim, back.look(SYS, 2, LATER).title, EPS)
    }

    @Test
    fun aSpotSavedByTheKeyNameRestoresItsRow() {
        val back = SettingsModel(2L, SettingsId(SETTINGS))
        back.restoreState(listOf(EFFECTS, arrayListOf<Any>(EFFECTS, "Crossfeed", 0f)))
        back.pivots = settingRows(full.copy(sound = SOUND))
        assertEquals(EFFECTS, back.names[back.pivot])
        assertEquals(SettingKey.Crossfeed.name, back.rows(back.pivot)[back.focusRow(back.pivot)].key)
    }

    @Test
    fun theFocusFadesLinearlyOverFocusAlpha() {
        val m = model()
        m.down(1, T0)
        assertEquals(0.4f, m.look(LIB, 1, T0).value, EPS)
        assertEquals(0.625f, m.look(LIB, 1, T0 + HALF_FADE).value, EPS)
        assertEquals(0.85f, m.look(LIB, 1, T0 + FADE).value, EPS)
        assertEquals(0.6f, m.look(LIB, 1, T0).sub, EPS)
        assertEquals(0.8f, m.look(LIB, 1, T0 + HALF_FADE).sub, EPS)
        assertEquals(1f, m.look(LIB, 1, T0 + FADE).sub, EPS)
        assertEquals(1f, m.look(LIB, 0, T0).title, EPS)
        assertEquals(0.8f, m.look(LIB, 0, T0 + HALF_FADE).title, EPS)
        assertEquals(0.6f, m.look(LIB, 0, T0 + FADE).title, EPS)
        assertEquals(1f, m.look(LIB, 1, T0 + HALF_FADE).title, EPS)
        assertEquals(1f, m.look(LIB, 1, T0 + HALF_FADE).glow ?: -1f, EPS)
    }

    @Test
    fun aSlopExitFadesTheTitleGlowAndATapHoldsItToTheReturnDelay() {
        val glow = Tok.motion_pressGlow.toLong()
        val back = Tok.motion_press.toLong()
        val hold = Tok.motion_touchReturnDelay.toLong()
        val m = model()
        m.down(1, T0)
        m.cancel(T0 + glow)
        assertEquals(0.5f, m.look(LIB, 1, T0 + glow + back / 2).glow ?: -1f, EPS)
        assertEquals(0f, m.look(LIB, 1, T0 + glow + back).glow ?: -1f, EPS)
        val t = model()
        t.down(1, T0)
        t.tap(1, T0 + glow)
        assertEquals(1f, t.look(LIB, 1, T0 + glow + hold - 1).glow ?: -1f, EPS)
        assertEquals(T0 + glow + hold, t.glow.due(T0 + glow))
        assertEquals(0f, t.look(LIB, 1, T0 + glow + hold).glow ?: -1f, EPS)
    }

    @Test
    fun aCutGestureClearsTheGlowAtOnce() {
        val glow = Tok.motion_pressGlow.toLong()
        val m = model()
        m.down(1, T0)
        m.cut()
        assertNull(m.look(LIB, 1, T0 + glow).glow)
    }

    @Test
    fun aPressedRowStaysLitToTheFocusFadeEndAfterTheUp() {
        val m = model()
        m.down(1, T0)
        m.cancel(T0)
        assertEquals(1f, m.look(LIB, 1, T0 + HALF_FADE).title, EPS)
        m.tick(T0 + FADE, false, false)
        assertNull(m.look(LIB, 1, T0 + FADE).glow)
        assertEquals(T0 + FADE, m.wakeAt(T0))
    }

    private val tops = intArrayOf(0, 43, 93, 160, 203)
    private val heights = intArrayOf(43, 50, 67, 43, 50)

    @Test
    fun theFocusFollowsTheScrollOverRowsOfThreeHeights() {
        assertEquals("a row scrolled above takes the first row whose top is in view", 2, clampFocusToView(0, tops, heights, 50, VIEW))
        assertEquals("a row half above moves the same way", 2, clampFocusToView(1, tops, heights, 60, VIEW))
        assertEquals("a row below takes the last row whose bottom is in view", 1, clampFocusToView(4, tops, heights, 0, VIEW))
        assertEquals("a row half below moves the same way", 1, clampFocusToView(2, tops, heights, 0, VIEW))
        assertEquals("a row still whole keeps the focus", 1, clampFocusToView(1, tops, heights, 0, VIEW))
        assertEquals("at the end the last row is whole", 4, clampFocusToView(4, tops, heights, 153, VIEW))
        assertEquals("at the end a row above takes the first whole one", 3, clampFocusToView(0, tops, heights, 153, VIEW))
    }

    @Test
    fun aTapScrollsItsRowIntoViewAndReturnsItsAct() {
        val m = model()
        m.switchTo(SYS, 0L)
        assertEquals(SettingsAct.About, m.tap(4, 0L)?.let(::actOf))
        assertEquals(4 * PITCH + PITCH - VIEW, m.aim)
        assertEquals(1, m.aimAt)
        assertEquals(SettingsAct.HomeRole, m.tap(0, 0L)?.let(::actOf))
    }

    private val dac = Outputs(listOf(Output.System, Output.BitPerfect, Output.Usb), dac = "Demo DAC", asks = true)

    private fun row(info: SettingsInfo, k: SettingKey) = settingRows(info).flatMap { it.rows }.first { it.key == k.name }

    @Test
    fun saverIsAnOffOnChargeChoiceFirstOnScreensWithItsSub() {
        val r = row(full, SettingKey.Saver)
        assertEquals("saver", r.title)
        assertEquals("on", r.value)
        assertEquals(listOf("off", "on", "charge"), r.words)
        assertEquals("CHARGE shows it on external power", r.sub)
        assertEquals("charge", row(full.copy(look = Look(saver = SaverMode.Charge)), SettingKey.Saver).value)
        assertEquals(mapOf(Look.SAVER_MODE to "off"), lookPick(SettingKey.Saver, 0))
        assertEquals(2, pickOf(SettingKey.Saver, "charge"))
        assertEquals(SaverMode.Off, Look.of(mapOf(Look.SAVER_MODE to "off")).saver)
        assertEquals(SaverMode.Off, Look.of(emptyMap(), SaverMode.Off).saver)
    }

    @Test
    fun powerShowsTheKeepRowsWithDockOnlyFromAndroid13() {
        val c = row(full, SettingKey.OnWhileCharging)
        assertEquals("on while charging", c.title)
        assertEquals("keeps the screen on while plugged in", c.sub)
        assertEquals(listOf("off", "any", "ac", "wireless"), c.words)
        assertEquals(listOf("off", "any", "ac", "wireless", "dock"), row(full.copy(dock = true), SettingKey.OnWhileCharging).words)
        assertEquals("off", row(full.copy(look = Look(keepCharge = KeepCharge.Dock)), SettingKey.OnWhileCharging).value)
        assertEquals(mapOf(Look.ON_WHILE_CHARGING to "ac"), lookPick(SettingKey.OnWhileCharging, 2))
        val p = row(full, SettingKey.OnWhilePlaying)
        assertEquals("on while playing", p.title)
        assertEquals("keeps now playing and lyrics on while music plays", p.sub)
        assertEquals(listOf("off", "on"), p.words)
        assertEquals(mapOf(Look.ON_WHILE_PLAYING to "on"), lookPick(SettingKey.OnWhilePlaying, 1))
        val l = Look.of(mapOf(Look.ON_WHILE_CHARGING to "wireless", Look.ON_WHILE_PLAYING to "on"))
        assertEquals(KeepCharge.Wireless, l.keepCharge)
        assertTrue(l.keepPlaying)
    }

    private fun has(info: SettingsInfo, k: SettingKey) = settingRows(info).flatMap { it.rows }.any { it.key == k.name }

    @Test
    fun theScreensPivotEndsWithNavBarOnByDefault() {
        assertFalse(has(full, SettingKey.NavBar))
        val shown = full.copy(navRow = true)
        assertEquals(listOf(SettingKey.Saver, SettingKey.SaverBlur, SettingKey.Quickplay, SettingKey.ArtistPhoto, SettingKey.ArtCredits, SettingKey.NavBar), keys(shown, SCREENS))
        val r = settingRows(shown).first { it.name == SCREENS }.rows.last()
        assertEquals(SettingKey.NavBar.name, r.key)
        assertEquals("nav bar", r.title)
        assertEquals("on", r.value)
        assertEquals(1, r.at)
        assertNull(r.sub)
        assertEquals(listOf("off", "on"), r.words)
        assertEquals(SettingKind.Choice, r.kind)
        assertNull(actOf(r))
        assertEquals("off", value(shown.copy(look = Look(navBar = false)), SettingKey.NavBar))
        r.values.forEachIndexed { i, w -> assertEquals(w, i, pickOf(SettingKey.NavBar, w)) }
    }

    @Test
    fun theScreensPivotEndsWithGesturesOffAfterNavBar() {
        assertFalse(has(full.copy(navRow = true), SettingKey.Gestures))
        val shown = full.copy(navRow = true, gestureRow = true)
        assertEquals(listOf(SettingKey.Saver, SettingKey.SaverBlur, SettingKey.Quickplay, SettingKey.ArtistPhoto, SettingKey.ArtCredits, SettingKey.NavBar, SettingKey.Gestures), keys(shown, SCREENS))
        val r = settingRows(shown).first { it.name == SCREENS }.rows.last()
        assertEquals("gestures", r.title)
        assertEquals("off", r.value)
        assertEquals(0, r.at)
        assertNull(r.sub)
        assertEquals(listOf("off", "on"), r.words)
        assertEquals(SettingKind.Choice, r.kind)
        assertNull(actOf(r))
        assertEquals("on", value(shown.copy(look = Look(gestures = true)), SettingKey.Gestures))
        r.values.forEachIndexed { i, w -> assertEquals(w, i, pickOf(SettingKey.Gestures, w)) }
    }

    @Test
    fun aGesturesPickWritesTheGesturesKey() {
        assertEquals(mapOf(Look.GESTURES to "on"), lookPick(SettingKey.Gestures, 1))
        assertEquals(mapOf(Look.GESTURES to "off"), lookPick(SettingKey.Gestures, 0))
        assertEquals("gestures", Look.GESTURES)
    }

    @Test
    fun aNavBarPickWritesTheNavBarKey() {
        assertEquals(mapOf(Look.NAV_BAR to "off"), lookPick(SettingKey.NavBar, 0))
        assertEquals(mapOf(Look.NAV_BAR to "on"), lookPick(SettingKey.NavBar, 1))
        assertFalse(Look.of(requireNotNull(lookPick(SettingKey.NavBar, 0))).navBar)
        assertTrue(Look.of(emptyMap()).navBar)
        assertEquals("navBar", Look.NAV_BAR)
    }

    @Test
    fun withNoSoundThereIsNoEffectsPivotAndNoOutputRow() {
        val names = settingRows(full.copy(usbAsk = true, outputs = dac)).map { it.name }
        assertFalse(EFFECTS in names)
        assertFalse(has(full, SettingKey.Output))
        assertEquals(listOf(SettingKey.UsbDac, SettingKey.SampleRate), keys(full.copy(usbAsk = true, outputs = dac), OUTPUT))
        assertEquals(
            listOf(SettingKey.Correction, SettingKey.Eq, SettingKey.Crossfeed, SettingKey.Tube, SettingKey.Width, SettingKey.ReplayGain, SettingKey.XFade),
            keys(full.copy(sound = SOUND), EFFECTS),
        )
        assertEquals(
            listOf(SettingKey.Output, SettingKey.UsbDac, SettingKey.DsdOutput, SettingKey.SampleRate),
            keys(full.copy(sound = SOUND, usbAsk = true, outputs = dac.copy(dop = false)), OUTPUT),
        )
    }

    @Test
    fun outputOffersTheOfferedOutputsAndAnOutputNotOfferedKeepsItsValueWithNoMark() {
        val one = row(full.copy(sound = SOUND), SettingKey.Output)
        assertEquals(listOf("android"), one.values)
        assertEquals("android", one.value)
        assertEquals(0, one.at)
        assertTrue(one.editable)
        assertNull(one.sub)
        val all = full.copy(sound = SOUND.copy(output = Output.Usb), usbAsk = true, outputs = dac)
        assertEquals(listOf("android", "bit perfect", "usb direct"), row(all, SettingKey.Output).values)
        assertEquals(2, row(all, SettingKey.Output).at)
        assertEquals(Output.BitPerfect, pickedOutput(all, 1))
        val gone = full.copy(sound = SOUND.copy(output = Output.Usb), usbAsk = true)
        val open = valueSheet(row(all, SettingKey.Output))
        assertEquals("a pick reads the list its open sheet was built from", Output.BitPerfect, pickedOutput(open, 1))
        assertNull("the current list no longer holds that index", pickedOutput(gone.copy(outputs = Outputs(listOf(Output.System))), 1))
        val r = row(gone, SettingKey.Output)
        assertEquals("usb direct", r.value)
        assertEquals(listOf("android"), r.values)
        val sh = valueSheet(r)
        assertEquals(-1, sh.mark)
        assertEquals(0, sh.focus)
    }

    @Test
    fun withNoUsbAskOutputHasNoUsbItemAndThereIsNoUsbDacRow() {
        val flip = full.copy(sound = SOUND, outputs = dac, usbAsk = false)
        assertEquals(listOf("android", "bit perfect"), row(flip, SettingKey.Output).values)
        assertFalse(has(flip, SettingKey.UsbDac))
    }

    @Test
    fun usbDacNamesTheDacAndItsNotes() {
        val on = full.copy(usbAsk = true)
        assertEquals("none", row(on, SettingKey.UsbDac).value)
        assertNull(row(on, SettingKey.UsbDac).sub)
        assertFalse(row(on, SettingKey.UsbDac).editable)
        assertEquals("Demo DAC", row(on.copy(outputs = dac), SettingKey.UsbDac).value)
        assertNull(row(on.copy(outputs = dac), SettingKey.UsbDac).sub)
        assertEquals("no permission", row(on.copy(outputs = dac.copy(usbWhy = "no permission")), SettingKey.UsbDac).sub)
        assertEquals("replug the dac", row(on.copy(outputs = dac.copy(usbWhy = "replug the dac")), SettingKey.UsbDac).sub)
        assertEquals("microphone off", row(on.copy(outputs = dac, micOff = true), SettingKey.UsbDac).sub)
        assertEquals("no permission, microphone off", row(on.copy(outputs = dac.copy(usbWhy = "no permission"), micOff = true), SettingKey.UsbDac).sub)
        assertEquals(SettingsAct.UsbAsk, actOf(row(on, SettingKey.UsbDac)))
    }

    @Test
    fun dsdOutputShowsOnlyWhileDopIsOfferedAndSampleRateReadsThePlayingRate() {
        assertFalse(has(full.copy(outputs = dac), SettingKey.DsdOutput))
        val pcm = row(full.copy(outputs = dac.copy(dop = false)), SettingKey.DsdOutput)
        assertEquals("pcm", pcm.value)
        assertEquals(listOf("dop", "pcm"), pcm.values)
        assertEquals(1, pcm.at)
        assertEquals("DoP skips EQ, crossfeed, tube, width", pcm.sub)
        assertEquals("dop", row(full.copy(outputs = dac.copy(dop = true)), SettingKey.DsdOutput).value)
        assertEquals("auto", value(full, SettingKey.SampleRate))
        assertEquals("auto 44100", value(full.copy(output = Format(44100, 16, 2)), SettingKey.SampleRate))
        assertFalse(row(full, SettingKey.SampleRate).editable)
        assertNull(actOf(row(full, SettingKey.SampleRate)))
    }

    @Test
    fun sampleRateReadsNoAudioOutputWhileTheOutputIsDown() {
        val playing = full.copy(output = Format(44100, 16, 2))
        assertEquals("no audio output while the output is down", "no audio output", value(playing.copy(noOutput = true), SettingKey.SampleRate))
        assertEquals("auto 44100", value(playing, SettingKey.SampleRate))
        assertFalse(row(playing.copy(noOutput = true), SettingKey.SampleRate).editable)
    }

    @Test
    fun theEffectsRowsReadEverySoundValue() {
        val crossfeeds = listOf(Crossfeed.Off to "off", Crossfeed.Default to "default", Crossfeed.ChuMoy to "chu moy", Crossfeed.JanMeier to "jan meier")
        for ((c, w) in crossfeeds) assertEquals(w, value(full.copy(sound = SOUND.copy(crossfeed = c)), SettingKey.Crossfeed))
        assertEquals("blends left and right", row(full.copy(sound = SOUND), SettingKey.Crossfeed).sub)
        for ((t, w) in listOf(Tube.Off to "off", Tube.Low to "low", Tube.Mid to "mid", Tube.High to "high")) {
            assertEquals(w, value(full.copy(sound = SOUND.copy(tube = t)), SettingKey.Tube))
        }
        assertEquals("adds tube harmonics", row(full.copy(sound = SOUND), SettingKey.Tube).sub)
        for ((g, w) in listOf(ReplayGain.Off to "off", ReplayGain.Track to "track", ReplayGain.Album to "album")) {
            assertEquals(w, value(full.copy(sound = SOUND.copy(replayGain = g)), SettingKey.ReplayGain))
        }
        assertEquals("plays at the ReplayGain tag level", row(full.copy(sound = SOUND), SettingKey.ReplayGain).sub)
        val widths = listOf(100 to "off", 50 to "50%", 75 to "75%", 125 to "125%", 150 to "150%", 200 to "200%")
        for ((n, w) in widths) assertEquals(w, value(full.copy(sound = SOUND.copy(width = n)), SettingKey.Width))
        assertEquals(listOf("off", "50%", "75%", "125%", "150%", "200%"), row(full.copy(sound = SOUND), SettingKey.Width).values)
        assertEquals("widens or narrows stereo", row(full.copy(sound = SOUND), SettingKey.Width).sub)
        assertEquals(SOUND.copy(width = 125), SOUND.withPick(SettingKey.Width, 3))
        assertEquals(SOUND.copy(crossfeed = Crossfeed.ChuMoy), SOUND.withPick(SettingKey.Crossfeed, 2))
    }

    @Test
    fun crossfadeIsAStepListHighToLowAndAValueOffTheListHasNoMark() {
        val off = row(full.copy(sound = SOUND), SettingKey.XFade)
        assertEquals("off", off.value)
        assertEquals(listOf("off", "1 s", "2 s", "3 s", "5 s"), off.values)
        assertEquals(listOf("5 s", "3 s", "2 s", "1 s", "off"), valueSheet(off).items)
        assertEquals(4, valueSheet(off).mark)
        assertNull(off.sub)
        assertEquals("1 s", value(full.copy(sound = SOUND.copy(crossfadeMs = 1000)), SettingKey.XFade))
        val five = row(full.copy(sound = SOUND.copy(crossfadeMs = 5000)), SettingKey.XFade)
        assertEquals("5 s", five.value)
        assertEquals(0, valueSheet(five).mark)
        val four = row(full.copy(sound = SOUND.copy(crossfadeMs = 4000)), SettingKey.XFade)
        assertEquals("4 s", four.value)
        assertEquals(-1, four.at)
        val sh = valueSheet(four)
        assertEquals(-1, sh.mark)
        assertEquals("the focus takes the nearest step, 3 s, as funeOS step_in", 1, sh.focus)
        assertEquals(SOUND.copy(crossfadeMs = 3000), SOUND.withPick(SettingKey.XFade, 1))
        assertEquals(SOUND, SOUND.copy(crossfadeMs = 2000).withPick(SettingKey.XFade, 4))
    }

    @Test
    fun correctionEqReadsOffWhileOffElseItsPresetAndLeadsEffectsTall() {
        val r = row(full.copy(sound = SOUND), SettingKey.Correction)
        assertEquals(listOf("correction eq", "off", "headphone correction before EQ"), listOf(r.title, r.value, r.sub))
        assertTrue("its block is two lines tall", r.tall)
        assertFalse(r.editable)
        assertEquals(SettingKey.Correction, keys(full.copy(sound = SOUND), EFFECTS).first())
        val preset = EqView(key = ROOM, presets = listOf(ROOM), shown = EqCurve(0, emptyList()))
        assertEquals(ROOM, value(full.copy(sound = SOUND, correction = eqValue(preset)), SettingKey.Correction))
        assertEquals("the eq row keeps its own value", "off", value(full.copy(sound = SOUND, correction = eqValue(preset)), SettingKey.Eq))
        assertEquals(SettingsAct.OpenCorrection, actOf(r))
    }

    @Test
    fun eqReadsOffWhileOffElseThePresetCustomOrMissingAndItsTapOpensThePage() {
        val preset = EqView(key = ROOM, presets = listOf(ROOM), shown = EqCurve(0, emptyList()))
        assertEquals("off", eqValue(EqView()))
        assertEquals(ROOM, eqValue(preset))
        assertEquals("off", eqValue(preset.copy(on = false)))
        assertEquals("custom", eqValue(EqView(key = "custom", shown = EqCurve(0, emptyList()))))
        assertEquals("$ROOM (missing)", eqValue(EqView(key = ROOM, missing = true)))
        val r = row(full.copy(sound = SOUND), SettingKey.Eq)
        assertEquals("off", r.value)
        assertFalse(r.editable)
        assertEquals(ROOM, value(full.copy(sound = SOUND, eq = eqValue(preset)), SettingKey.Eq))
        assertEquals(SettingsAct.OpenEq, actOf(r))
    }

    @Test
    fun lastFmShowsOnlyWithAnAppKeyAndListenBrainzAlways() {
        assertFalse(has(full, SettingKey.LastFm))
        assertTrue(has(full, SettingKey.ListenBrainz))
        val keyed = full.copy(scrobble = ScrobbleView(appKey = true))
        assertEquals(
            listOf(SettingKey.DefaultHome, SettingKey.LastFm, SettingKey.ListenBrainz, SettingKey.LyricsOnline, SettingKey.MadeUp, SettingKey.About),
            keys(keyed, SYSTEM),
        )
        assertEquals("off", value(keyed, SettingKey.LastFm))
        assertEquals("sign in", value(keyed.copy(scrobble = ScrobbleView(lastFm = true, appKey = true)), SettingKey.LastFm))
        val user = keyed.copy(scrobble = ScrobbleView(lastFm = true, lastFmUser = "funefan", lastFmNote = "offline", appKey = true))
        assertEquals("funefan", value(user, SettingKey.LastFm))
        assertEquals("offline", row(user, SettingKey.LastFm).sub)
        assertNull(row(keyed, SettingKey.LastFm).sub)
        assertEquals("sign in", value(keyed.copy(scrobble = ScrobbleView(listenBrainz = true, appKey = true)), SettingKey.ListenBrainz))
        val sh = scrobbleSheet(ScrobbleService.LastFm, user)
        assertEquals("last.fm", sh.title)
        assertEquals("funeOS's toggle order, player/ui/rowdesc.cpp:101", listOf("off", "on", "sign out"), sh.items)
        assertEquals(listOf("", "", "funefan"), sh.values)
        assertEquals(1, sh.mark)
        assertEquals(1, sh.focus)
        assertEquals(SettingsAct.SignOut(ScrobbleService.LastFm), sh.acts[2])
        assertEquals(SettingKey.LastFm.name, sh.edit)
        assertEquals(SettingsAct.SignIn(ScrobbleService.ListenBrainz), scrobbleSheet(ScrobbleService.ListenBrainz, keyed).acts[2])
        assertEquals(0, scrobbleSheet(ScrobbleService.ListenBrainz, keyed).mark)
    }

    @Test
    fun twoSourcesShowARowEachInOrderWithTheirMoves() {
        val two = full.copy(sources = listOf("netease" to true, "lrclib" to false))
        assertEquals(
            listOf(SettingKey.DefaultHome, SettingKey.ListenBrainz, SettingKey.LyricsOnline, SettingKey.LyricsSource1, SettingKey.LyricsSource2, SettingKey.MadeUp, SettingKey.About),
            keys(two, SYSTEM),
        )
        val first = row(two, SettingKey.LyricsSource1)
        val second = row(two, SettingKey.LyricsSource2)
        assertEquals(listOf("netease", "on"), listOf(first.title, first.value))
        assertEquals(listOf("lrclib", "off"), listOf(second.title, second.value))
        assertEquals("the first has no MOVE UP", listOf("off", "on", MOVE_DOWN), first.values)
        assertEquals("the last has no MOVE DOWN", listOf("off", "on", MOVE_UP), second.values)
        assertEquals(1, first.at)
        assertEquals(0, second.at)
        assertTrue("no source rows with no second source", SettingKey.LyricsSource1 !in keys(full, SYSTEM))
    }

    @Test
    fun lyricsOnlineAndMadeUpLibraryAreValueSheetsAndThereIsNoDebugRow() {
        assertEquals("off", value(full, SettingKey.LyricsOnline))
        assertEquals("on", value(full.copy(lyrics = true), SettingKey.LyricsOnline))
        assertNull(row(full, SettingKey.LyricsOnline).sub)
        assertEquals(listOf("off", "on"), row(full, SettingKey.LyricsOnline).values)
        assertEquals(1, row(full.copy(lyrics = true), SettingKey.LyricsOnline).at)
        val made = row(full.copy(madeUp = MADE_HUGE), SettingKey.MadeUp)
        assertEquals("huge", made.value)
        assertEquals(listOf("off", "main", "huge"), made.values)
        assertEquals(MADE_MAIN, pickedMadeUp(1))
    }

    @Test
    fun aValueSheetTakesTheRowTitleLowercasedWithTheFocusAndMarkOnTheCurrentValue() {
        val r = row(full.copy(sound = SOUND.copy(tube = Tube.Mid)), SettingKey.Tube)
        val sh = valueSheet(r)
        assertEquals("tube", sh.title)
        assertEquals(listOf("off", "low", "mid", "high"), sh.items)
        assertEquals(2, sh.focus)
        assertEquals(2, sh.mark)
        assertTrue(sh.wrap)
        assertEquals("Tube", sh.edit)
        assertEquals("high", r.values[3])
        assertEquals("stereo width", valueSheet(row(full.copy(sound = SOUND), SettingKey.Width)).title)
        assertTrue(row(full.copy(sound = SOUND), SettingKey.Tube).editable)
    }

    @Test
    fun thePivotIsSavedByItsNameAcrossPivotsThatComeAndGo() {
        val m = model()
        m.pivots = settingRows(full.copy(sound = SOUND))
        assertEquals(listOf(OUTPUT, EFFECTS, LIBRARY, DISPLAY, SCREENS, POWER, SYSTEM), m.names)
        m.switchTo(m.names.indexOf(LIBRARY), 0L)
        assertEquals(2, m.pivot)
        val saved = m.state()
        val back = SettingsModel(2L, SettingsId(SETTINGS))
        back.pivots = settingRows(full)
        back.pivot = m.pivot
        back.restoreState(saved)
        assertEquals("index 2 is display under this info; the name keeps library", LIB, back.pivot)
        back.pivots = settingRows(full.copy(sound = SOUND))
        assertEquals(2, back.pivot)
        assertEquals(LIBRARY, back.names[back.pivot])
    }

    @Test
    fun aPivotAppearingDuringASwitchKeepsTheLeavingSideByName() {
        val m = model()
        m.switchTo(SYS, 0L)
        assertEquals(LIB, m.switchFrom)
        m.pivots = settingRows(full.copy(sound = SOUND))
        assertEquals(LIBRARY, m.names[m.switchFrom])
        assertEquals(SYSTEM, m.names[m.pivot])
    }

    @Test
    fun aSheetLiftsTheFocusedRowAboveItsPanelAsFuneOsLiftFocus() {
        val t = intArrayOf(0, 100, 200, 300)
        val h = intArrayOf(100, 100, 100, 100)
        assertEquals(100, settingsLift(t, h, 2, 0, 50, 250, LIFT_GUTTER))
        assertEquals("a row already above the panel stays", 0, settingsLift(t, h, 0, 0, 50, 250, LIFT_GUTTER))
        assertEquals("a lift more than a gutter past the content top is none", 0, settingsLift(t, h, 3, 0, 50, 100, LIFT_GUTTER))
        assertEquals("a lift a gutter or less past the content top lifts the row to it", 300, settingsLift(t, h, 3, 0, 50, 130, LIFT_GUTTER))
        val m = model()
        m.switchTo(SYS, 0L)
        m.down(4, 0L)
        m.cancel(0L)
        m.edit(SettingKey.About.name, true)
        assertTrue(m.look(SYS, 4, LATER).edit)
        assertEquals(1f, m.look(SYS, 4, LATER).value, EPS)
        assertTrue("premise: the lift passes the list end", 3 * PITCH > m.base(SYS))
        assertTrue(m.lift(0, PITCH * 2))
        assertEquals("lower_bound of tops at 129 is row 3", 3 * PITCH, m.aim)
        assertEquals("the reach raises the limit past the list end", 3 * PITCH, m.limit(SYS))
        assertEquals("the pad spans the reach past the content", 3 * PITCH + VIEW - m.content(SYS), m.pad(SYS))
        m.drop(Tok.motion_scroll)
        assertEquals("the drop returns to the list end, as Scroll::drop", m.base(SYS), m.aim)
        assertEquals("the drop takes Decel", Curves.decel, m.aimCurve)
        assertEquals(3 * PITCH, m.pane(SYS).reach)
        m.aimEnded(m.aimAt)
        assertEquals("the reach goes once the drop ends", 0, m.pane(SYS).reach)
        assertEquals(m.base(SYS), m.limit(SYS))
        m.endEdit()
        assertFalse(m.look(SYS, 4, LATER).edit)
    }

    @Test
    fun theAimKindFollowsTheLiftTheDropAndEveryEnd() {
        val m = model()
        m.switchTo(SYS, 0L)
        m.down(4, 0L)
        m.cancel(0L)
        m.edit(SettingKey.About.name, true)
        assertEquals(AimKind.None, m.aimKind)
        assertTrue(m.lift(0, PITCH * 2))
        assertEquals(AimKind.Lift, m.aimKind)
        m.aimEnded(m.aimAt - 1)
        assertEquals("an older aim's end leaves the rise", AimKind.Lift, m.aimKind)
        m.drop(Tok.motion_scroll)
        assertEquals("a close during the rise drops from its reach", AimKind.Drop, m.aimKind)
        m.aimEnded(m.aimAt)
        assertEquals(AimKind.None, m.aimKind)
        m.endEdit()
        m.tap(4, LATER)
        assertEquals("a tap's aim into view", AimKind.Into, m.aimKind)
        m.stopAim()
        assertEquals(AimKind.None, m.aimKind)
    }

    @Test
    fun thePowerPivotShowsTheSleepTimerOnlyWhenThePlayerServesIt() {
        assertFalse(has(full, SettingKey.Sleep))
        val on = full.copy(sleep = true)
        assertEquals(listOf(OUTPUT, LIBRARY, DISPLAY, SCREENS, POWER, SYSTEM), settingRows(on).map { it.name })
        assertEquals(listOf(SettingKey.Sleep, SettingKey.OnWhileCharging, SettingKey.OnWhilePlaying), keys(on, POWER))
        val r = row(on, SettingKey.Sleep)
        assertEquals("sleep timer", r.title)
        assertNull(r.sub)
        assertEquals(SettingKind.Draft, r.kind)
        assertTrue("the row draws editable", r.editable)
        assertEquals(SettingsAct.Value(SettingKey.Sleep), actOf(r))
    }

    @Test
    fun theSleepTimerRowReadsTheMinutesLeftOrOff() {
        val on = full.copy(sleep = true)
        assertEquals("off", value(on, SettingKey.Sleep))
        assertEquals("45 min left", value(on.copy(sleepLeft = 45), SettingKey.Sleep))
        assertEquals("a part minute rounds up", 45, sleepLeftMinutes(NOW + 44 * MINUTE + MILLI, NOW))
        assertEquals("a passed deadline reads 0", 0, sleepLeftMinutes(NOW - MILLI, NOW))
        assertEquals(0, sleepLeftMinutes(null, NOW))
        assertEquals("off", value(on.copy(sleepLeft = sleepLeftMinutes(NOW - MILLI, NOW)), SettingKey.Sleep))
    }

    @Test
    fun theSleepSheetListsTheStepsDownToOffAndFocusesTheNearest() {
        val on = full.copy(sleep = true)
        fun sheet(left: Int) = sleepSheet(on.copy(sleepLeft = left), true)
        val off = sheet(0)
        assertEquals("sleep timer", off.title)
        assertEquals("the token's steps in every build", sleepSteps.reversed().map { if (it == 0) "off" else "$it min" }, off.items)
        assertEquals(STEPS, off.items)
        assertEquals(STEP_MINUTES.map { SettingsAct.Sleep(it) }, off.acts)
        assertEquals(0, off.lead)
        assertEquals("off focuses off", 6, off.focus)
        assertEquals("off marks off", 6, off.mark)
        assertTrue(off.wrap)
        assertTrue(off.lift)
        assertEquals(SettingKey.Sleep.name, off.edit)
        val run = sheet(45)
        assertEquals(listOf("45 min left") + STEPS, run.items)
        assertEquals(listOf(null) + off.acts, run.acts)
        assertEquals(1, run.lead)
        assertEquals("45 left focuses 45", 4, run.focus)
        assertEquals("45 left marks 45", 4, run.mark)
        assertEquals("44 left focuses 45", 4, sheet(44).focus)
        assertEquals("44 left marks nothing", -1, sheet(44).mark)
        assertEquals("75 left: a tie takes the lower, 60", 3, sheet(75).focus)
        assertEquals(-1, sheet(75).mark)
        assertEquals("105 left: a tie takes the lower, 90", 2, sheet(105).focus)
        assertEquals(-1, sheet(105).mark)
        val again = sleepSheet(on.copy(sleepLeft = 44), false)
        assertEquals(listOf("44 min left") + STEPS, again.items)
        assertEquals("a live reopen leaves the focus to the menu", -1, again.focus)
        assertEquals("a live reopen leaves the mark to the menu", -1, again.mark)
    }

    @Test
    fun theLibraryPivotShowsPlayThroughOnlyWithThePlayModes() {
        assertEquals(listOf(SettingKey.Folders, SettingKey.Rescan), keys(full, LIBRARY))
        val on = full.copy(modes = PlayPrefs())
        assertEquals(listOf(SettingKey.Folders, SettingKey.Rescan, SettingKey.PlayThrough, SettingKey.Resume), keys(on, LIBRARY))
        val r = row(on, SettingKey.PlayThrough)
        assertEquals("play through", r.title)
        assertEquals("what plays when the queue ends", r.sub)
        assertEquals(SettingKind.Choice, r.kind)
        assertEquals(listOf("off", "folders", "albums", "playlist", "library"), r.words)
        assertEquals("off", r.value)
        assertEquals("albums", value(full.copy(modes = PlayPrefs(PlayThrough.Albums)), SettingKey.PlayThrough))
        assertEquals(3, pickOf(SettingKey.PlayThrough, "playlist"))
        assertEquals(PlayThrough.Library, pickedThrough(4))
    }

    @Test
    fun resumeFollowsPlayThroughWithItsModesAndSub() {
        val on = full.copy(modes = PlayPrefs())
        val r = row(on, SettingKey.Resume)
        assertEquals("resume", r.title)
        assertEquals("restores the queue at power on", r.sub)
        assertEquals(SettingKind.Choice, r.kind)
        assertEquals(listOf("off", "track", "position"), r.words)
        assertEquals("position", r.value)
        assertEquals("track", value(full.copy(modes = PlayPrefs(resume = ResumeMode.Track)), SettingKey.Resume))
        assertEquals("off", value(full.copy(modes = PlayPrefs(resume = ResumeMode.Off)), SettingKey.Resume))
        assertEquals(1, pickOf(SettingKey.Resume, "track"))
        assertEquals(ResumeMode.Position, pickedResume(2))
    }

    @Test
    fun thePlaylistSheetListsFavoritesThenTheListsAndMarksTheCurrentOne() {
        val loading = throughSheet(null, null)
        assertEquals("playlist", loading.title)
        assertEquals(listOf("loading"), loading.items)
        assertTrue(loading.readOnly)
        val rows = listOf(Row(7, Kind.Playlist, "night", "", null), Row(9, Kind.Playlist, "drive", "", null))
        val sh = throughSheet(rows, Listing.PlaylistTracks(9))
        assertEquals("playlist", sh.title)
        assertEquals(listOf("favorites", "night", "drive"), sh.items)
        assertEquals(listOf(Listing.Favorites, Listing.PlaylistTracks(7), Listing.PlaylistTracks(9)).map { SettingsAct.ThroughList(it) }, sh.acts)
        assertFalse(sh.readOnly)
        assertEquals(2, sh.mark)
        assertEquals(2, sh.focus)
        assertEquals(0, throughSheet(rows, Listing.Favorites).mark)
        assertEquals(-1, throughSheet(rows, null).mark)
        assertEquals(0, throughSheet(rows, null).focus)
    }

    private companion object {
        val PHOTO_SOURCES = listOf(
            SettingsSource("deezer", "deezer", false),
            SettingsSource("commons", "commons", true, use = SettingsUse(2, 700_000)),
            SettingsSource("fanarttv", "fanart.tv", true, false),
        )
        const val LIB = 1
        const val SYS = 5
        const val HUE = 120
        val SOUND = Sound(false, 0, ReplayGain.Off, 0f, Crossfeed.Off, 100, Tube.Off, Output.System, null, null, null)
        const val ROOM = "Room One"
        const val PITCH = 43
        const val LIFT_GUTTER = 30
        const val VIEW = 100
        const val SHORT = 60
        const val T0 = 1000L
        const val HALF_FADE = 100L
        const val FADE = 200L
        const val EPS = 0.0001f
        const val LATER = 10_000L
        const val NOW = 1_000_000_000_000L
        const val MILLI = 1_000_000L
        const val MINUTE = 60_000_000_000L
        val STEP_MINUTES = listOf(120, 90, 60, 45, 30, 15, 0)
        val STEPS = listOf("120 min", "90 min", "60 min", "45 min", "30 min", "15 min", "off")
    }
}
