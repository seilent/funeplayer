package net.seilent.funeplayer.launcher.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import net.seilent.funekit.Scale
import net.seilent.funekit.gen.Tok
import net.seilent.funekit.kit.Band
import net.seilent.funekit.kit.Chrome
import net.seilent.funekit.kit.RowInk
import net.seilent.funekit.kit.Word
import net.seilent.funekit.kit.motion.MoveForms
import net.seilent.funekit.kit.pageGround
import net.seilent.funekit.kit.stack.DrawRecord
import net.seilent.funekit.kit.stack.HomePaint
import net.seilent.funekit.kit.stack.HomeSide
import net.seilent.funekit.kit.stack.PageKind
import net.seilent.funekit.kit.stack.PagePaint
import net.seilent.funekit.kit.stack.PageSide
import net.seilent.funekit.kit.stack.shifted
import net.seilent.funekit.kit.touch.ListTouch
import net.seilent.funekit.screens.music.MusicPage
import net.seilent.funekit.kit.thumb as drawThumb

class DrawerPagePaint(
    private val drawer: Drawer,
    private val rows: List<DrawerRow>,
    private val touch: ListTouch,
    private val bands: List<Band>,
    private val accent: Color,
    private val accentOff: Boolean,
    private val ink: (DrawerRow) -> RowInk,
    override val item: Int,
) : PagePaint {
    private val g = drawer.geo
    override val chrome: Chrome = drawer.chrome
    override val header: Word = drawer.chrome.header
    override val grounded: Boolean = true
    override val kind: PageKind = PageKind.Plain
    override val top: Int = g.top
    override val bottom: Int = g.bottom

    override val count: Int = rows.size
    override val scroll: Int get() = touch.px

    override fun rowY(i: Int): Int = g.top + i * g.pitch

    override fun DrawScope.ground(leave: Float, arrive: Float) = pageGround(bands, accent, leave, arrive)

    override fun DrawScope.row(i: Int, y: Int, now: Long, rec: DrawRecord?, name: String) {
        val r = rows[i]
        val look = drawer.look(i, r.app != null, now)
        val k = ink(r)
        shifted(rec, 0f, y.toFloat()) {
            drawerRow(drawer, k, look, accent, accentOff, r.app?.let { drawer.st.shown[it] })
            rec?.row("$name.row$i", k, drawer.s, size.width.toInt(), look.alpha, look.focused, 1f, look.glow != null, accent, accentOff, true)
        }
    }

    override fun thumbFade(at: Long): Float = drawer.fade.at(at)

    override fun DrawScope.thumb(fade: Float, rec: DrawRecord?, name: String) {
        val r = drawer.thumbAt(count, scroll) ?: return
        drawThumb(r, fade)
        rec?.thumbParts("$name.thumb", r, Tok.scrollbar_alpha * fade, bands, accent)
    }
}

class LauncherSides(
    val forms: MoveForms,
    private val home: Scale,
    private val homePaint: HomePaint,
    private val off: () -> Float,
    private val drawer: PageSide?,
    private val settings: (Screen.Paged) -> PageSide?,
    private val music: (Screen.Music) -> PageSide?,
) {
    fun home(): HomeSide = HomeSide(home, homePaint, off())

    fun side(p: Screen?): PageSide? = when (p) {
        null -> null
        Screen.Drawer -> drawer
        is Screen.Music -> music(p)
        is Screen.Settings -> settings(p)
        is Screen.Eq -> settings(p)
        is Screen.Rescan -> settings(p)
        is Screen.ArtBrowse -> settings(p)
        is Screen.ArtPick -> settings(p)
    }
}

fun launcherSides(
    home: Scale,
    page: Scale,
    homePaint: HomePaint,
    off: () -> Float,
    drawer: PagePaint?,
    np: Scale = page,
    settings: (Screen.Paged) -> PagePaint? = { null },
    music: (Screen.Music) -> PagePaint? = { null },
): LauncherSides =
    LauncherSides(MoveForms.board(page.board), home, homePaint, off, drawer?.let { PageSide(page, it) }, { sc -> settings(sc)?.let { PageSide(page, it) } }) { m ->
        music(m)?.let { PageSide(if (m.page == MusicPage.NowPlaying) np else page, it) }
    }
