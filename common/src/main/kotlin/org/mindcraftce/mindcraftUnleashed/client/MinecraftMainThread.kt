package org.mindcraftce.mindcraftUnleashed.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.minecraft.client.Minecraft
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

suspend fun awaitUntil(
    timeoutMs: Long,
    intervalMs: Long = 25,
    condition: suspend () -> Boolean,
): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        if (condition()) return true
        delay(intervalMs)
    }
    return condition()
}

const val CLEANUP_TIMEOUT_MS = 2_000L

// non-cancellable with a timeout so main-thread tasks dropped on disconnect can't hang
suspend fun cleanup(timeoutMs: Long = CLEANUP_TIMEOUT_MS, block: suspend () -> Unit) {
    withContext(NonCancellable) {
        if (withTimeoutOrNull(timeoutMs) { block() } == null) {
            cleanupLogger.warn("Cleanup did not finish within {}ms, skipping remaining steps", timeoutMs)
        }
    }
}

private val cleanupLogger = LoggerFactory.getLogger("MindcraftCleanup")

// Minecraft.disconnect() calls dropAllTasks() on its own queue, which drops raw client.execute
// runnables and leaves suspended callers waiting forever. Keep our own queue and drain it from
// client.execute as well as client tick and disconnect hooks.
internal class MainThreadQueue(
    private val isMainThread: () -> Boolean,
    private val scheduleDrain: (Runnable) -> Unit,
) {
    private val pending = ConcurrentLinkedQueue<PendingTask>()
    private val drainRunnable = Runnable { drain() }
    @Volatile private var shutdownReason: String? = null

    private class PendingTask(
        private val runTask: () -> Unit,
        private val cancelTask: (CancellationException) -> Unit,
    ) {
        private val done = AtomicBoolean(false)

        fun markDone(): Boolean = done.compareAndSet(false, true)

        fun run() {
            if (done.compareAndSet(false, true)) runTask()
        }

        fun cancel(cause: CancellationException): Boolean {
            if (!done.compareAndSet(false, true)) return false
            cancelTask(cause)
            return true
        }
    }

    suspend fun <T> run(block: () -> T): T {
        if (isMainThread()) return block()
        shutdownReason?.let { throw CancellationException(it) }
        return suspendCancellableCoroutine { cont ->
            val task = PendingTask(
                runTask = {
                    if (!cont.isActive) return@PendingTask
                    val result = try {
                        Result.success(block())
                    } catch (e: Throwable) {
                        Result.failure(e)
                    }
                    if (cont.isActive) cont.resumeWith(result)
                },
                cancelTask = { cause ->
                    if (cont.isActive) cont.cancel(cause)
                },
            )
            pending.add(task)
            shutdownReason?.let { reason ->
                if (task.markDone()) pending.remove(task)
                if (cont.isActive) cont.cancel(CancellationException(reason))
                return@suspendCancellableCoroutine
            }
            cont.invokeOnCancellation {
                if (task.markDone()) pending.remove(task)
            }
            try {
                scheduleDrain(drainRunnable)
            } catch (e: Throwable) {
                if (task.markDone()) pending.remove(task)
                throw e
            }
        }
    }

    fun drain(maxTasks: Int = DEFAULT_MAX_DRAIN_TASKS) {
        var ran = 0
        while (ran < maxTasks) {
            val task = pending.poll() ?: return
            task.run()
            ran++
        }
        if (pending.isNotEmpty() && shutdownReason == null) {
            scheduleDrain(drainRunnable)
        }
    }

    fun rescheduleIfPending() {
        if (pending.isNotEmpty() && shutdownReason == null) {
            scheduleDrain(drainRunnable)
        }
    }

    fun shutdown(reason: String = "Minecraft client shutting down") {
        shutdownReason = reason
        val cause = CancellationException(reason)
        while (true) {
            val task = pending.poll() ?: break
            task.cancel(cause)
        }
    }

    private companion object {
        const val DEFAULT_MAX_DRAIN_TASKS = 256
    }
}

private val mainThreadQueue = MainThreadQueue(
    isMainThread = { Minecraft.getInstance().isSameThread },
    scheduleDrain = { Minecraft.getInstance().execute(it) },
)

internal fun drainMainThreadTasks() = mainThreadQueue.drain()

internal fun rescheduleMainThreadDrain() = mainThreadQueue.rescheduleIfPending()

internal fun shutdownMainThreadTasks(reason: String = "Minecraft client shutting down") =
    mainThreadQueue.shutdown(reason)

suspend fun <T> onMainThread(block: () -> T): T = mainThreadQueue.run(block)
