package net.seilent.funeplayer.engine

import android.util.Log
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory

private const val TAG = "fp-player"

internal fun stopping(
    name: String,
    log: (String, Throwable) -> Unit = { m, e -> Log.e(TAG, m, e) },
    threads: ThreadFactory = ThreadFactory { r -> Thread(r, name).apply { isDaemon = true } },
): ScheduledExecutorService = object : ScheduledThreadPoolExecutor(1, threads) {
    init {
        executeExistingDelayedTasksAfterShutdownPolicy = false
    }

    override fun afterExecute(r: Runnable, t: Throwable?) {
        super.afterExecute(r, t)
        if (r !is Future<*> || !r.isDone || r.isCancelled) return
        try {
            r.get()
        } catch (e: ExecutionException) {
            val cause = e.cause ?: e
            if (cause is VirtualMachineError) throw cause
            log("$name stopped", cause)
            shutdown()
        }
    }
}
