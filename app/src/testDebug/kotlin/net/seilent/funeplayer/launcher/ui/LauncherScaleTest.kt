package net.seilent.funeplayer.launcher.ui

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageInfo
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.os.UserManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import net.seilent.funekit.Dpi
import net.seilent.funekit.FuneTheme
import net.seilent.funekit.Insets
import net.seilent.funekit.Nav
import net.seilent.funekit.Surface
import net.seilent.funekit.Window
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Edges
import net.seilent.funekit.kit.chromeOf
import net.seilent.funekit.kit.home.HomeGeo
import net.seilent.funekit.kit.home.HomeInk
import net.seilent.funekit.kit.motion.MoveKind
import net.seilent.funekit.kit.motion.Part
import net.seilent.funekit.kit.motion.Prop
import net.seilent.funekit.kit.pxSize
import net.seilent.funekit.kit.stack.PageStack
import net.seilent.funekit.kit.stack.Phase
import net.seilent.funekit.px
import net.seilent.funekit.scale
import net.seilent.funeplayer.launcher.Apps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1080dp-h2160dp-mdpi")
class LauncherScaleTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val context: Application = RuntimeEnvironment.getApplication()
    private val me = Process.myUserHandle()
    private val none = Insets(0, 0, 0, 0)
    private val dpi = Dpi(403.411f, 403.411f, 440, 1080, 2160, 1, 1080, 2160)
    private val window = Window(1080, 2160, 34, Insets(0, 66, 0, 0), Insets(0, 0, 0, 132), none, none, none, dpi)
    private val home = scale(window, Nav.Buttons, Surface.Home)
    private val page = scale(window, Nav.Buttons, Surface.Page)
    private lateinit var stack: PageStack<Screen>
    private lateinit var homeInk: HomeInk

    private fun install(pkg: String, label: String) {
        shadowOf(context.packageManager).installPackage(PackageInfo().apply {
            packageName = pkg
            longVersionCode = 1
            lastUpdateTime = 100
            applicationInfo = ApplicationInfo().apply { packageName = pkg }
        })
        val ai = ActivityInfo().apply {
            packageName = pkg
            name = "$pkg.Main"
            nonLocalizedLabel = label
            applicationInfo = ApplicationInfo().apply {
                packageName = pkg
                nonLocalizedLabel = label
            }
        }
        val statesClass = Class.forName("android.content.pm.IncrementalStatesInfo")
        val states = statesClass.getConstructor(Boolean::class.javaPrimitiveType, Float::class.javaPrimitiveType, Long::class.javaPrimitiveType).newInstance(false, 1f, 0L)
        val internalClass = Class.forName("android.content.pm.LauncherActivityInfoInternal")
        val internal = internalClass.getConstructor(ActivityInfo::class.java, statesClass, UserHandle::class.java).newInstance(ai, states, me)
        val info = LauncherActivityInfo::class.java.getDeclaredConstructor(Context::class.java, internalClass).apply { isAccessible = true }.newInstance(context, internal)
        shadowOf(context.getSystemService(LauncherApps::class.java)).addActivity(me, info)
    }

    private fun launcher() {
        val apps = Apps(context, Handler(Looper.getMainLooper()))
        rule.setContent {
            FuneTheme(page) {
                Box(Modifier.pxSize(page.widthPx, page.heightPx)) {
                    LauncherPages(apps, { null }, home, page, 0, false, {}, onInks = { i, _ -> homeInk = i }) { stack = it }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }

    private fun settle() {
        rule.runOnUiThread { Snapshot.sendApplyNotifications() }
        rule.mainClock.advanceTimeBy(SETTLE, ignoreFrameDuration = true)
        rule.runOnUiThread { Snapshot.sendApplyNotifications() }
        rule.mainClock.advanceTimeBy(FRAME)
        sync()
    }

    private fun sync() {
        val d = rule.mainClock.currentTime - SystemClock.uptimeMillis()
        if (d > 0) ShadowSystemClock.advanceBy(Duration.ofMillis(d))
    }

    private fun tap(o: Offset) {
        rule.onRoot().performTouchInput {
            down(o)
            up()
        }
        settle()
    }

    private fun exitSlot(sp: Float): Edges {
        val x0 = px(Tok.jumpLeft - Tok.jumpGap / 2, sp)
        val y0 = px(Tok.jumpTop - Tok.jumpGap / 2, sp)
        val d = px(Tok.jumpPitch, sp)
        return Edges(x0, y0, x0 + d, y0 + d)
    }

    private fun Edges.has(o: Offset) = o.x >= x0 && o.x < x1 && o.y >= y0 && o.y < y1

    @Test
    fun theDrawerJumpGridTakesItsExitTapAtTheFitBaseCellNotThePageBaseOne() {
        shadowOf(context.getSystemService(UserManager::class.java)).addUserProfile(me)
        for (i in 1..5) install("com.example.p$i", "A0$i")
        launcher()
        rule.runOnIdle { stack.push(Screen.Drawer, MoveKind.T2w) }
        settle()
        assertEquals(Phase.Rest, stack.phase)
        assertEquals(Screen.Drawer, stack.top)
        val g = DrawerGeo(page)
        assertEquals(listOf(356, 163), listOf(g.top, g.pitch))
        tap(Offset(540f, g.top + g.pitch / 2f))
        assertNotNull(stack.overlay)
        val fit = exitSlot(home.stdPpu)
        val paged = exitSlot(page.stdPpu)
        assertEquals(listOf(36, 78, 288, 330), listOf(fit.x0, fit.y0, fit.x1, fit.y1))
        assertEquals(listOf(23, 52, 189, 218), listOf(paged.x0, paged.y0, paged.x1, paged.y1))
        val pageOnly = Offset(30f, 60f)
        assertTrue(paged.has(pageOnly) && !fit.has(pageOnly))
        tap(pageOnly)
        assertNotNull(stack.overlay)
        val fitOnly = Offset(250f, 300f)
        assertTrue(fit.has(fitOnly) && !paged.has(fitOnly))
        tap(fitOnly)
        assertNull(stack.overlay)
        assertEquals(Screen.Drawer, stack.top)
    }

    @Test
    fun aT2TakesItsWordStartFromHomeAndItsWordEndFromThePage() {
        launcher()
        rule.runOnIdle {
            stack.push(Screen.Drawer, MoveKind.T2)
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeBy(START)
        assertEquals(Phase.Exit, stack.phase)
        val keys = homeKeys(false)
        val item = keys.indexOf(HomeKey.Apps)
        val fonts = createFontFamilyResolver(context)
        val d = Density(1f)
        val chrome = chromeOf(TextMeasurer(fonts, d, LayoutDirection.Ltr), fonts, page, d, DRAWER, emptyList(), null)
        val s = stack.move.span(Part.Word, Prop.S)!!
        val x = stack.move.span(Part.Word, Prop.X)!!
        val y = stack.move.span(Part.Word, Prop.Y)!!
        val face = homeInk.names[item]
        val hw = chrome.header
        assertEquals("the home item word over the header word, by ink width", (face.inkRight - face.inkLeft) / (hw.inkRight - hw.inkLeft), s.first, INK_EPS)
        assertEquals(1f, s.second, 0f)
        assertEquals(234f, x.first, 0f)
        assertEquals(Math.round(HomeGeo(home, keys.size).baseline(item) * home.stdPpu).toFloat(), y.first, 0f)
        assertEquals(chrome.headerRestX(), x.second, 0f)
        assertEquals(154f, y.second, 0f)
    }

    companion object {
        private const val INK_EPS = 1e-4f
        private const val START = 32L
        private const val FRAME = 16L
        private const val SETTLE = 1000L
    }
}
