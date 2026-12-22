package dev.asdevs.signalr_flutter

import microsoft.aspnet.signalr.client.SignalRFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Regression tests for `IllegalStateException: Reply already submitted`
 * (DartMessenger$Reply.reply <- SignalRHostApi$1.error <- connect()).
 */
class ReplyOnceTest {

    /**
     * Behaves like the Pigeon reply behind [SignalrApi.Result]: the Flutter
     * engine accepts one reply per message and throws on a second one.
     */
    private class StrictResult<T> : SignalrApi.Result<T> {
        val successes = mutableListOf<T?>()
        val errors = mutableListOf<Throwable>()
        private val replies = AtomicInteger(0)

        override fun success(result: T) {
            submit()
            successes.add(result)
        }

        override fun error(error: Throwable) {
            submit()
            errors.add(error)
        }

        private fun submit() {
            if (replies.incrementAndGet() > 1) {
                throw IllegalStateException("Reply already submitted")
            }
        }
    }

    /** Attaches the start-future callbacks the same way the plugin's connect() does. */
    private fun attachLikeConnect(future: SignalRFuture<Void>, reply: ReplyOnce<String>) {
        future.done { reply.success("connection-id") }
        future.onError { t -> reply.error(t) }
    }

    @Test
    fun startFutureErrorAfterSuccessRepliesOnce() {
        // The production crash: start() completes, the app is connected, and a
        // later transport error is reported on the same start future.
        val result = StrictResult<String>()
        val future = SignalRFuture<Void>()
        attachLikeConnect(future, ReplyOnce(result))

        future.setResult(null)
        future.triggerError(RuntimeException("long polling request failed"))
        future.triggerError(RuntimeException("long polling request failed again"))

        assertEquals(listOf<String?>("connection-id"), result.successes)
        assertTrue(result.errors.isEmpty())
    }

    @Test
    fun repeatedStartFutureErrorsReplyOnceWithTheFirstError() {
        val result = StrictResult<String>()
        val future = SignalRFuture<Void>()
        attachLikeConnect(future, ReplyOnce(result))

        val first = RuntimeException("negotiation failed")
        future.triggerError(first)
        future.triggerError(RuntimeException("transport failed"))

        assertTrue(result.successes.isEmpty())
        assertEquals(1, result.errors.size)
        assertSame(first, result.errors.single())
    }

    @Test
    fun errorsQueuedBeforeTheCallbackIsAttachedReplyOnce() {
        // SignalRFuture replays every queued error to a newly attached callback.
        val result = StrictResult<String>()
        val future = SignalRFuture<Void>()
        future.triggerError(RuntimeException("first"))
        future.triggerError(RuntimeException("second"))

        attachLikeConnect(future, ReplyOnce(result))

        assertEquals(1, result.errors.size)
        assertEquals("first", result.errors.single().message)
    }

    @Test
    fun withoutTheGuardTheSameSequenceThrows() {
        // Documents the scenario itself: the unguarded wiring replies twice.
        val result = StrictResult<String>()
        val future = SignalRFuture<Void>()
        future.done { result.success("connection-id") }
        future.setResult(null)

        val thrown = assertThrows(IllegalStateException::class.java) {
            result.error(RuntimeException("long polling request failed"))
        }
        assertEquals("Reply already submitted", thrown.message)
    }

    @Test
    fun reportsWhetherTheReplyWasForwarded() {
        val result = StrictResult<String>()
        val reply = ReplyOnce(result)

        assertTrue(reply.error(RuntimeException("failed")))
        assertFalse(reply.success("late"))
        assertFalse(reply.error(RuntimeException("late")))

        assertEquals(1, result.errors.size)
        assertTrue(result.successes.isEmpty())
    }

    @Test
    fun nullResultIsAccepted() {
        val reply = ReplyOnce<String>(null)

        assertTrue(reply.success("id"))
        assertFalse(reply.error(RuntimeException("late")))
    }

    @Test
    fun concurrentCompletionsReplyOnce() {
        repeat(200) {
            val result = StrictResult<String>()
            val reply = ReplyOnce(result)
            val threads = 8
            val pool = Executors.newFixedThreadPool(threads)
            val start = CountDownLatch(1)
            val forwarded = AtomicInteger(0)

            repeat(threads) { i ->
                pool.execute {
                    start.await()
                    val sent = if (i % 2 == 0) {
                        reply.success("id")
                    } else {
                        reply.error(RuntimeException("failed"))
                    }
                    if (sent) forwarded.incrementAndGet()
                }
            }
            start.countDown()
            pool.shutdown()
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))

            assertEquals(1, forwarded.get())
            assertEquals(1, result.successes.size + result.errors.size)
        }
    }
}
