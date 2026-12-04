package net.seilent.funeplayer.engine

class Built<T : Any>(private val log: (String, Throwable) -> Unit) {
    private val lock = Any()
    private var value: T? = null
    private val waiting = ArrayList<(T) -> Unit>()

    fun get(): T? = synchronized(lock) { value }

    fun on(f: (T) -> Unit) {
        val v = synchronized(lock) { value.also { if (it == null) waiting += f } } ?: return
        run(f, v)
    }

    fun set(v: T) {
        val now = synchronized(lock) {
            if (value != null) return
            value = v
            ArrayList(waiting).also { waiting.clear() }
        }
        for (f in now) run(f, v)
    }

    private fun run(f: (T) -> Unit, v: T) {
        runCatching { f(v) }.onFailure { log("built callback failed", it) }
    }
}
