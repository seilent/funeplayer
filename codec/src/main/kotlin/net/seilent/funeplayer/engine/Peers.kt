package net.seilent.funeplayer.engine

import net.seilent.funekit.api.EngineEvent
import net.seilent.funekit.api.PlayerState
import net.seilent.funeplayer.wire.Item
import net.seilent.funeplayer.wire.Reply

sealed interface Push {
    class Attached(val seq: Long) : Push
    class Replied(val id: Long, val reply: Reply) : Push
    class Stated(val state: PlayerState) : Push
    class Evented(val seq: Long, val event: EngineEvent) : Push
    class Changed(val item: Item) : Push
}

enum class Sent { Ok, Retry, Gone }

interface PeerSink {
    fun link(): Boolean
    fun unlink()
    fun send(p: Push): Sent
}

interface SleepStore {
    val name: String
    fun read(): Result<String?>
    fun write(text: String): Boolean
    fun sweep()
}
