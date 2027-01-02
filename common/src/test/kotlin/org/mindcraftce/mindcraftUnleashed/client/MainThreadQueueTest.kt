package org.mindcraftce.mindcraftUnleashed.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class MainThreadQueueTest {

    @Test
    fun runsInlineWhenAlreadyOnMainThread() = runBlocking {
        var scheduled = 0
        val queue = MainThreadQueue(
            isMainThread = { true },
            scheduleDrain = { scheduled++ },
        )
        assertEquals(42, queue.run { 42 })
        assertEquals(0, scheduled)
    }

    @Test
    fun resumesAfterMinecraftDisconnectDropsQueuedRunnables() = runBlocking {
        val mcQueue = ConcurrentLinkedQueue<Runnable>()
        val scheduled = CountDownLatch(2)
        val queue = MainThreadQueue(
            isMainThread = { false },
            scheduleDrain = {
                mcQueue.add(it)
                scheduled.countDown()
            },
        )

        val first = async(Dispatchers.Default) { queue.run { "mode" } }
        val second = async(Dispatchers.Default) { queue.run { "brain" } }
        assertTrue(scheduled.await(2, TimeUnit.SECONDS))

        // Simulate Minecraft.disconnect() -> BlockableEventLoop.dropAllTasks()
        mcQueue.clear()
        assertFalse(first.isCompleted)
        assertFalse(second.isCompleted)

        // ClientHooks.onDisconnect() reschedules drain (and ClientHooks.onClientTickEnd() calls drain())
        queue.rescheduleIfPending()
        assertTrue(mcQueue.isNotEmpty())
        while (true) {
            val r = mcQueue.poll() ?: break
            r.run()
        }

        assertEquals("mode", withTimeout(2_000) { first.await() })
        assertEquals("brain", withTimeout(2_000) { second.await() })
    }

    @Test
    fun tickDrainRecoversEvenWithoutDisconnectHook() = runBlocking {
        val mcQueue = ConcurrentLinkedQueue<Runnable>()
        val scheduled = CountDownLatch(1)
        val queue = MainThreadQueue(
            isMainThread = { false },
            scheduleDrain = {
                mcQueue.add(it)
                scheduled.countDown()
            },
        )

        val job = async(Dispatchers.Default) { queue.run { "respawn" } }
        assertTrue(scheduled.await(2, TimeUnit.SECONDS))

        // Drop Minecraft's queue without calling rescheduleIfPending()
        mcQueue.clear()

        // Next client tick drains our queue directly
        queue.drain()
        assertEquals("respawn", withTimeout(2_000) { job.await() })
    }

    @Test
    fun cancelledCallerDoesNotExecuteBlock() = runBlocking {
        val mcQueue = ConcurrentLinkedQueue<Runnable>()
        val scheduled = CountDownLatch(1)
        val ran = AtomicBoolean(false)
        val queue = MainThreadQueue(
            isMainThread = { false },
            scheduleDrain = {
                mcQueue.add(it)
                scheduled.countDown()
            },
        )

        val job = async(Dispatchers.Default) {
            queue.run {
                ran.set(true)
                "never"
            }
        }
        assertTrue(scheduled.await(2, TimeUnit.SECONDS))
        job.cancel()
        job.join()

        queue.drain()
        assertFalse(ran.get())
    }

    @Test
    fun exceptionPropagatesWithoutBlockingLaterTasks() = runBlocking {
        supervisorScope {
            val scheduled = CountDownLatch(2)
            val queue = MainThreadQueue(
                isMainThread = { false },
                scheduleDrain = { scheduled.countDown() },
            )

            val failing = async(Dispatchers.Default) {
                queue.run { throw IllegalStateException("boom") }
            }
            val succeeding = async(Dispatchers.Default) {
                queue.run { "ok" }
            }
            assertTrue(scheduled.await(2, TimeUnit.SECONDS))

            queue.drain()

            assertEquals("ok", withTimeout(2_000) { succeeding.await() })
            val err = assertThrows(IllegalStateException::class.java) {
                runBlocking { failing.await() }
            }
            assertEquals("boom", err.message)
        }
    }

    @Test
    fun shutdownCancelsPendingAndRejectsNewCallers() = runBlocking {
        val scheduled = CountDownLatch(1)
        val queue = MainThreadQueue(
            isMainThread = { false },
            scheduleDrain = { scheduled.countDown() },
        )

        val pending = async(Dispatchers.Default) { queue.run { "never" } }
        assertTrue(scheduled.await(2, TimeUnit.SECONDS))

        queue.shutdown("closing")

        assertThrows(CancellationException::class.java) {
            runBlocking { withTimeout(2_000) { pending.await() } }
        }
        assertThrows(CancellationException::class.java) {
            runBlocking { queue.run { "also never" } }
            Unit
        }
    }

    @Test
    fun drainCapsSinglePassAndReschedulesRemainder() = runBlocking {
        val reschedules = AtomicInteger(0)
        val scheduled = CountDownLatch(3)
        val queue = MainThreadQueue(
            isMainThread = { false },
            scheduleDrain = {
                reschedules.incrementAndGet()
                scheduled.countDown()
            },
        )

        val jobs = List(3) { i -> async(Dispatchers.Default) { queue.run { i } } }
        assertTrue(scheduled.await(2, TimeUnit.SECONDS))
        val beforeDrain = reschedules.get()

        queue.drain(maxTasks = 2)
        delay(20)
        assertEquals(2, jobs.count { it.isCompleted })
        assertTrue(reschedules.get() > beforeDrain)

        queue.drain(maxTasks = 2)
        assertEquals(listOf(0, 1, 2), withTimeout(2_000) { jobs.map { it.await() } })
    }
}
