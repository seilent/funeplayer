package net.seilent.funeplayer.launcher

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import net.seilent.funekit.kit.quickplay.QpData
import net.seilent.funekit.kit.quickplay.QpItem
import net.seilent.funekit.kit.quickplay.QpKind
import net.seilent.funekit.kit.quickplay.qpAppId
import net.seilent.funekit.screens.host.QpSource

class AppQuickplay(private val source: QpSource, private val apps: Apps, scope: CoroutineScope) : QpSource by source {
    override val changes: Flow<Any> = combine(source.changes, apps.list.map { it.quickplay }.distinctUntilChanged()) { s, a -> s to a }

    override val artRevision: StateFlow<Long> = combine(source.artRevision, apps.list) { r, l -> r to l }.runningFold(0L) { n, _ -> n + 1 }.stateIn(scope, SharingStarted.Eagerly, 0L)

    override suspend fun load(tiles: Int): QpData {
        val d = source.load(tiles)
        return d.copy(pins = d.pins + apps.list.value.quickplay.map { QpItem(QpKind.App, qpAppId(it.key), it.name, it) })
    }

    override suspend fun play(item: QpItem): Boolean {
        if (item.kind != QpKind.App) return source.play(item)
        val app = (item.art as? AppEntry)?.let { apps.find(it.key) } ?: return false
        return apps.launch(app, null, null)
    }

    override suspend fun appArt(item: QpItem, maxSide: Int): ByteArray? = (item.art as? AppEntry)?.let { apps.tileIcon(it, maxSide) }

    override suspend fun unpin(item: QpItem): Boolean {
        val app = item.art as? AppEntry ?: return false
        if (!apps.quickplayed(app)) return false
        apps.pinQuickplay(app, false)
        return true
    }
}
