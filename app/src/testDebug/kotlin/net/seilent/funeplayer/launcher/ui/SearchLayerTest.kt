package net.seilent.funeplayer.launcher.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.rememberTextMeasurer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import net.seilent.funekit.Dpi
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Scale
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.kit.Ink
import net.seilent.funekit.kit.groundBands
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.rememberChrome
import net.seilent.funekit.kit.rememberCovers
import net.seilent.funekit.kit.touch.Arbiter
import net.seilent.funekit.kit.touch.Swipes
import net.seilent.funekit.kit.touch.arbiter
import net.seilent.funekit.scale
import net.seilent.funekit.api.Kind
import net.seilent.funekit.api.Library
import net.seilent.funekit.api.LibraryView
import net.seilent.funekit.api.Listing
import net.seilent.funekit.api.Page
import net.seilent.funekit.fake.Fake
import net.seilent.funekit.fake.FakeSet
import net.seilent.funeplayer.frozenFake
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.screens.music.MusicSource
import net.seilent.funekit.screens.music.hub.HubGeo
import net.seilent.funekit.screens.music.hub.HubLayer
import net.seilent.funekit.screens.music.hub.HubModel
import net.seilent.funekit.screens.music.hub.SEARCH_ALBUMS
import net.seilent.funekit.screens.music.hub.SEARCH_PIVOTS
import net.seilent.funekit.screens.music.hub.SEARCH_SONGS
import net.seilent.funekit.screens.music.hub.hubDraw
import net.seilent.funekit.screens.music.hub.musicModel
import net.seilent.funekit.screens.music.search.ImeInsets
import net.seilent.funekit.screens.music.search.SearchField
import net.seilent.funekit.screens.music.search.SearchQuery
import net.seilent.funekit.screens.music.search.searchWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import kotlin.math.min

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w720dp-h1280dp-mdpi")
class SearchLayerTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val none = Insets(0, 0, 0, 0)
    private val a105 = scale(Window(A105_W, A105_H, SDK, none, none, none, none, none), Nav.None, Surface.Page)
    private var imeNow by mutableIntStateOf(0)
    private var imeTarget by mutableIntStateOf(0)
    private val ime = ImeInsets({ imeNow }, { imeTarget })
    private var backs = 0
    private var gate: CompletableDeferred<Unit>? = null
    private var albumFails = 0
    private lateinit var fake: Fake
    private lateinit var geo: HubGeo

    private fun gated(v: LibraryView): LibraryView = object : LibraryView by v {
        override suspend fun sections(listing: Listing): ByteArray {
            if (listing is Listing.Search && listing.kind == Kind.Album && albumFails > 0) {
                albumFails--
                throw IOException("album sections")
            }
            return v.sections(listing)
        }

        override suspend fun page(listing: Listing, offset: Int, count: Int): Page {
            if (listing is Listing.Search && listing.kind == Kind.Song && count == 0) gate?.await()
            return v.page(listing, offset, count)
        }
    }

    private fun hub(query: String, s: Scale = a105, set: FakeSet = FakeSet.Demo, pivot: Int = 0): HubModel {
        fake = frozenFake(set)
        val library = object : Library by fake.library {
            override fun view(): LibraryView = gated(fake.library.view())

            override fun view(generation: Long): LibraryView = gated(fake.library.view(generation))
        }
        val music = MusicSource(library, fake.player, fake.quickplay, fake.favorites, fake.playlists, fake.lyrics)
        val m = musicModel(0L, MusicPage.Search(query)) as HubModel
        m.select(pivot)
        geo = HubGeo(s)
        rule.setContent {
            FuneTheme(s) {
                val a = remember { Arbiter(s) }
                val chrome = rememberChrome(s, "search", SEARCH_PIVOTS)
                val tm = rememberTextMeasurer()
                val fonts = LocalFontFamilyResolver.current
                val density = LocalDensity.current
                val covers = rememberCovers()
                val draw = remember(m) { hubDraw(m, s, tm, fonts, density, covers, Ink.white, true, chrome) }
                Box(Modifier.pxSize(s.widthPx, s.heightPx).arbiter(a, Swipes(false, false, false, { false }, { _, _ -> }))) {
                    HubLayer(
                        m, draw, chrome, music, a, groundBands(s.heightPx, true), { 0L },
                        live = true, visible = true, frozen = false, hideFocus = false, snap = 0,
                        onBack = { backs++ }, onJump = {}, ime = ime,
                    )
                }
            }
        }
        rule.waitForIdle()
        return m
    }

    private fun open(m: HubModel) {
        rule.runOnUiThread { m.openField() }
        rule.waitForIdle()
        assertTrue("premise: the field is open", m.search!!.open)
    }

    private fun setIme(now: Int, target: Int) {
        rule.runOnUiThread {
            imeNow = now
            imeTarget = target
            Snapshot.sendApplyNotifications()
        }
        rule.waitForIdle()
    }

    private val field get() = rule.onNode(hasSetTextAction())

    private fun rowY(m: HubModel, r: Int): Float = (geo.top + m.pane.track.topOf(r) + (m.pane.track.topOf(r + 1) - m.pane.track.topOf(r)) / 2).toFloat()

    @Test
    fun aDoneWithTextRunsTheSearchAndClosesTheField() {
        val m = hub(QUERY)
        open(m)
        field.performTextReplacement(EMPTY_HITS)
        rule.waitForIdle()
        assertEquals(EMPTY_HITS, m.search!!.text)
        field.performImeAction()
        rule.waitForIdle()
        assertEquals(EMPTY_HITS, m.committed())
        assertFalse(m.search!!.open)
        assertEquals(0, backs)
    }

    @Test
    fun anEmptyDoneDoesNothingAndKeepsTheFieldOpen() {
        val m = hub(QUERY)
        open(m)
        field.performTextReplacement("")
        rule.waitForIdle()
        field.performImeAction()
        rule.waitForIdle()
        assertTrue(m.search!!.open)
        assertEquals(QUERY, m.committed())
    }

    @Test
    fun aFieldFocusedWithTheImeAtTheBottomIsNeverArmed() {
        val m = hub(QUERY)
        open(m)
        rule.mainClock.autoAdvance = false
        repeat(FRAMES) { rule.mainClock.advanceTimeByFrame() }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertTrue(m.search!!.open)
        assertEquals(0, backs)
    }

    @Test
    fun theArmedImeFallingResetsTheFieldToTheCommittedQuery() {
        val m = hub(QUERY)
        open(m)
        field.performTextReplacement(TYPED)
        rule.waitForIdle()
        setIme(IME, IME)
        setIme(0, 0)
        assertFalse(m.search!!.open)
        assertEquals(QUERY, m.search!!.text)
        assertEquals(QUERY, m.committed())
        assertEquals("a page with a committed query stays", 0, backs)
    }

    @Test
    fun theImesOwnHideOnAFirstOpenPopsThePage() {
        val m = hub("")
        open(m)
        field.performTextReplacement(TYPED)
        rule.waitForIdle()
        setIme(IME, IME)
        setIme(0, 0)
        assertFalse(m.search!!.open)
        assertEquals(1, backs)
    }

    @Test
    fun aBackWhileFocusedWithNoImeClosesTheFieldAndKeepsThePage() {
        val m = hub(QUERY)
        open(m)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertFalse(m.search!!.open)
        assertEquals(0, backs)
    }

    @Test
    fun theListEndsAtTheSettledImeTopOnTheA105() {
        val m = hub(QUERY)
        assertEquals(geo.view, m.pane.track.view)
        setIme(IME, IME)
        assertEquals(min(geo.bottom, A105_H - IME) - geo.top, m.pane.track.view)
        setIme(0, 0)
        assertEquals(geo.view, m.pane.track.view)
    }

    @Test
    @Config(qualifiers = "w1080dp-h2160dp-mdpi")
    fun theListEndsAtTheSettledImeTopOnThePageBase() {
        val dpi = Dpi(403.411f, 403.411f, 440, 1080, 2160, 1, 1080, 2160)
        val s = scale(Window(P_W, P_H, SDK, none, none, none, none, none, dpi), Nav.None, Surface.Page)
        assertTrue("premise: the page base", s.fit != null)
        val m = hub(QUERY, s)
        setIme(P_IME, P_IME)
        assertEquals(min(geo.bottom, P_H - P_IME) - geo.top, m.pane.track.view)
    }

    @Test
    fun midRiseTheListTakesTheTargetNotTheCurrentInset() {
        val m = hub(QUERY)
        setIme(MID, IME)
        assertEquals(min(geo.bottom, A105_H - IME) - geo.top, m.pane.track.view)
    }

    @Test
    fun aResizeUnderAFingerWaitsForItsUp() {
        val m = hub(QUERY)
        rule.onRoot().performTouchInput { down(Offset(X, rowY(m, 2))) }
        rule.waitForIdle()
        assertTrue("premise: the list is pressed", m.lists[0].pressed)
        setIme(IME, IME)
        assertEquals(geo.view, m.pane.track.view)
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(min(geo.bottom, A105_H - IME) - geo.top, m.pane.track.view)
    }

    @Test
    fun aTapOnTheQueryRowOpensTheField() {
        val m = hub(QUERY)
        assertFalse(m.search!!.open)
        rule.onRoot().performTouchInput { click(Offset(X, rowY(m, 0))) }
        rule.waitForIdle()
        assertTrue(m.search!!.open)
    }

    @Test
    fun aQueryRowTapWithTheFieldOpenKeepsTheTypedText() {
        val m = hub(QUERY)
        open(m)
        field.performTextReplacement(TYPED)
        rule.waitForIdle()
        assertEquals("premise: the typed text is in the model", TYPED, m.search!!.text)
        val opens = m.search!!.opens
        val shows = m.search!!.shows
        rule.onRoot().performTouchInput { click(Offset(X, rowY(m, 0))) }
        rule.waitForIdle()
        assertTrue(m.search!!.open)
        assertEquals(TYPED, m.search!!.text)
        assertEquals("no new open", opens, m.search!!.opens)
        assertEquals("the tap asks the keyboard again", shows + 1, m.search!!.shows)
        field.assertIsFocused()
        field.assertTextEquals(TYPED)
    }

    @Test
    fun aClosedFieldEnteringTheCompositionLeavesTheWindowFocus() {
        val other = FocusRequester()
        var shown by mutableStateOf(false)
        val q = SearchQuery(QUERY)
        rule.setContent {
            Column {
                BasicTextField(rememberTextFieldState(), Modifier.testTag(OTHER).focusRequester(other))
                if (shown) SearchField(q, ime, { false }, {}, {})
            }
        }
        rule.runOnIdle { other.requestFocus() }
        rule.onNodeWithTag(OTHER).assertIsFocused()
        rule.runOnIdle { shown = true }
        rule.waitForIdle()
        rule.onNodeWithTag(OTHER).assertIsFocused()
    }

    @Test
    fun aLandingLostToAFailedReadRunsAtTheNextPaneLoad() {
        val m = hub(QUERY)
        open(m)
        field.performTextReplacement(MAIN_QUERY)
        rule.waitForIdle()
        albumFails = 1
        field.performImeAction()
        rule.waitForIdle()
        assertEquals("premise: the landing read failed", 0, albumFails)
        assertTrue("premise: the landing waits", m.search!!.landing)
        rule.runOnIdle { m.select(SEARCH_ALBUMS) }
        rule.waitForIdle()
        assertFalse("the landing ran at the albums load", m.search!!.landing)
    }

    @Test
    fun aDownOnTheChromeWithTheFieldOpenClosesIt() {
        val m = hub(QUERY)
        open(m)
        field.performTextReplacement(TYPED)
        rule.waitForIdle()
        assertTrue("premise: a down above the list", CHROME_Y < geo.top)
        rule.onRoot().performTouchInput { down(Offset(X, CHROME_Y)) }
        rule.waitForIdle()
        assertFalse(m.search!!.open)
        assertEquals(QUERY, m.search!!.text)
        assertEquals(0, backs)
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
    }

    @Test
    fun theInvisibleFieldIsHiddenFromAccessibilityAndKeepsItsTextAction() {
        val m = hub(QUERY)
        open(m)
        field.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility))
        field.performTextReplacement(TYPED)
        rule.waitForIdle()
        assertEquals(TYPED, m.search!!.text)
    }

    @Test
    fun theQueryRowCarriesTheSearchForAccessibility() {
        val m = hub(QUERY)
        val row = rule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText) and hasClickAction() and
                SemanticsMatcher.keyNotDefined(SemanticsProperties.HideFromAccessibility),
        )
        row.assertTextEquals(QUERY)
        assertFalse("premise: the field is closed right before the click", m.search!!.open)
        row.performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        assertTrue("the row's click opens the field", m.search!!.open)
        field.performTextReplacement(TYPED)
        rule.waitForIdle()
        row.assertTextEquals(TYPED)
    }

    @Test
    fun aResultDownWithTheFieldOpenClosesItWithNoPop() {
        val m = hub(QUERY)
        open(m)
        field.performTextReplacement(TYPED)
        rule.waitForIdle()
        rule.onRoot().performTouchInput { down(Offset(X, rowY(m, 2))) }
        rule.waitForIdle()
        assertFalse(m.search!!.open)
        assertEquals(QUERY, m.search!!.text)
        assertEquals(0, backs)
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
    }

    @Test
    fun theFieldTakesAtMostSixtyFourBytes() {
        val m = hub(QUERY)
        open(m)
        val ascii = "a".repeat(CAP)
        field.performTextReplacement(ascii)
        rule.waitForIdle()
        assertEquals(ascii, m.search!!.text)
        field.performTextInput("a")
        rule.waitForIdle()
        assertEquals("a 65th byte is refused", ascii, m.search!!.text)
        val kana = KANA.repeat(KANA_FITS)
        field.performTextReplacement(kana)
        rule.waitForIdle()
        assertEquals(kana, m.search!!.text)
        field.performTextInput(KANA)
        rule.waitForIdle()
        assertEquals("a 22nd kana, 66 bytes, is refused whole", kana, m.search!!.text)
    }

    @Test
    fun aGenerationMigratesTheSearchOnlyOnceTheFingerIsUp() {
        val m = hub(MAIN_QUERY, set = FakeSet.Main, pivot = SEARCH_SONGS)
        assertTrue("premise: the songs pane has rows", (m.pane.map?.count ?: 0) > 3)
        rule.onRoot().performTouchInput { down(Offset(X, rowY(m, 2))) }
        rule.waitForIdle()
        val old = m.pane.gen
        rule.runOnUiThread {
            runBlocking { fake.library.removeRoot(fake.library.roots.value.last().uri) }
            Snapshot.sendApplyNotifications()
        }
        assertNotEquals(old, fake.library.generation.value)
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.waitForIdle()
        assertEquals(old, m.pane.gen)
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(fake.library.generation.value, m.pane.gen)
    }

    @Test
    fun theCountWordWaitsForItsReadThroughBothViews() {
        gate = CompletableDeferred()
        val m = hub(QUERY)
        open(m)
        field.performTextReplacement(QUERY_B)
        rule.mainClock.advanceTimeBy(SETTLE)
        rule.waitForIdle()
        assertEquals("", m.search!!.word)
        rule.runOnUiThread { gate!!.complete(Unit) }
        rule.waitForIdle()
        val n = runBlocking { fake.library.view().page(Listing.Search(QUERY_B, Kind.Song), 0, 0).total }
        assertEquals(searchWord(n), m.search!!.word)
    }

    private companion object {
        const val SDK = 35
        const val A105_W = 720
        const val A105_H = 1280
        const val P_W = 1080
        const val P_H = 2160
        const val P_IME = 900
        const val IME = 500
        const val MID = 200
        const val X = 300f
        const val FRAMES = 5
        const val CAP = 64
        const val KANA = "あ"
        const val KANA_FITS = 21
        const val QUERY = "name"
        const val QUERY_B = "aster"
        const val TYPED = "abc"
        const val OTHER = "other"
        const val CHROME_Y = 4f
        const val EMPTY_HITS = "zzqx"
        const val MAIN_QUERY = "e"
        const val SETTLE = 1000L
    }
}
