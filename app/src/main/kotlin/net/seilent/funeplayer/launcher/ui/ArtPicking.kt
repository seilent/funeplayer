package net.seilent.funeplayer.launcher.ui

import android.graphics.BitmapFactory
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntRect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.seilent.funekit.api.Disconnected
import net.seilent.funekit.api.FailFast
import net.seilent.funekit.api.Refused
import net.seilent.funekit.artist.Names
import net.seilent.funekit.artist.PickLink
import net.seilent.funekit.kit.art.configFor
import net.seilent.funekit.screens.settings.BrowseView
import net.seilent.funekit.screens.settings.PickTile
import net.seilent.funekit.screens.settings.PickView
import net.seilent.funeplayer.client.Photos
import net.seilent.funeplayer.ui.settings.ArtTarget
import net.seilent.funeplayer.wire.Reply
import net.seilent.funeplayer.wire.TileRef
import kotlin.coroutines.CoroutineContext

class BrowseRun(
    private val photos: Photos,
    private val scope: CoroutineScope,
    val target: ArtTarget,
    private val px: Int,
    private val log: (String) -> Unit,
    private val work: CoroutineContext = Dispatchers.Default,
) {
    val view = MutableStateFlow(BrowseView())
    var session = 0L
        private set
    private var query: String? = null
    private var refs: List<TileRef> = emptyList()
    private var job: Job? = null

    fun search(text: String) {
        val q = text.trim()
        if (q.isEmpty() || query?.let { Names.fold(it) == Names.fold(q) } == true) return
        start(q)
    }

    fun start(text: String) {
        val was = session
        job?.cancel()
        query = text.ifEmpty { target.name }
        refs = emptyList()
        view.value = BrowseView()
        job = scope.launch(FailFast) {
            try {
                if (was != 0L) photos.stop(was)
                val id = withContext(NonCancellable) { photos.browse(target.name, target.mbid, px, text) }
                if (!isActive) {
                    withContext(NonCancellable) { photos.stop(id) }
                    return@launch
                }
                session = id
                load(id)
            } catch (e: Disconnected) {
                log("browse: ${e.message}")
            } catch (e: Refused) {
                log("browse: ${e.message}")
            }
        }
    }

    fun tileOf(n: Int): Int? = refs.getOrNull(n)?.n

    fun stop() {
        job?.cancel()
        val s = session
        if (s == 0L) return
        scope.launch(FailFast) {
            try {
                photos.stop(s)
            } catch (e: Disconnected) {
                log("browse stop: ${e.message}")
            }
        }
    }

    private suspend fun load(id: Long) {
        val images = ArrayList<ImageBitmap?>()
        var sections = emptyList<String>()
        var lines = emptyMap<String, String>()
        var ended = false
        fun shown() {
            view.value = BrowseView(sections, refs.mapIndexed { i, t -> PickTile(t.section, t.caption, images.getOrNull(i)) }, lines, ended)
        }
        suspend fun read(): Boolean {
            val a = photos.tiles(id, refs.size)
            val from = refs.size
            sections = a.sections
            lines = a.lines
            refs = refs + a.tiles
            repeat(a.tiles.size) { images += null }
            ended = a.ended
            shown()
            for (k in from until refs.size) {
                images[k] = image(photos.tile(id, refs[k].n), work)
                shown()
            }
            return ended
        }
        if (read()) return
        photos.browsing.filter { it.session == id }.first { read() }
    }
}

internal suspend fun image(b: ByteArray?, work: CoroutineContext): ImageBitmap? {
    if (b == null) return null
    val opts = BitmapFactory.Options().apply { inPreferredConfig = configFor(Build.VERSION.SDK_INT, false) }
    return withContext(work) { BitmapFactory.decodeByteArray(b, 0, b.size, opts) }?.asImageBitmap()
}

internal suspend fun pickViews(photos: Photos, r: Reply.Offers, work: CoroutineContext = Dispatchers.Default): List<PickView>? {
    return r.offers.mapIndexed { n, o ->
        val w = o.window?.let { IntRect(it.x, it.y, it.x + it.w, it.y + it.h) }
        PickView(image(photos.preview(r.id, n), work) ?: if (o.w == 0) ImageBitmap(1, 1) else return null, w, o.label)
    }
}

internal fun refusal(r: Reply.Offers?, views: List<PickView>?): String? = if (views == null && r != null && r.offers.isNotEmpty()) PickLink.UNREACHABLE else r?.refused

internal fun offerUnshown(r: Reply.Offers?, views: List<PickView>?): Long? = r?.takeIf { views == null && it.offers.isNotEmpty() }?.id

internal fun offerLeft(picked: MutableSet<Long>, s: Screen): Long? = (s as? Screen.ArtPick)?.takeIf { !picked.remove(it.entry) }?.offer

internal fun pickLeaves(pages: List<Screen>, pick: Screen.ArtPick): Set<Screen> {
    val under = pages.getOrNull(pages.indexOf(pick) - 1)
    return setOfNotNull(pick, under?.takeIf { pick.browse && it is Screen.ArtBrowse && it.target == pick.target })
}
