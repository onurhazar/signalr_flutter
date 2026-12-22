package dev.asdevs.signalr_flutter

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Completes a Pigeon [SignalrApi.Result] at most once.
 *
 * A Pigeon reply can be sent a single time; a second one makes the Flutter
 * engine throw `IllegalStateException: Reply already submitted`, which crashes
 * the app. The SignalR client's `SignalRFuture` gives no such guarantee:
 * `triggerError` runs the error callbacks on every call, so a start future can
 * report an error after it has already completed (a transport error on a live
 * connection), or report several errors for one failed start.
 *
 * Only the first [success] or [error] is forwarded; later calls are dropped and
 * return false. Safe to call from any thread.
 */
internal class ReplyOnce<T>(private val result: SignalrApi.Result<T>?) {

    private val replied = AtomicBoolean(false)

    fun success(value: T?): Boolean {
        if (!replied.compareAndSet(false, true)) return false
        result?.success(value)
        return true
    }

    fun error(error: Throwable): Boolean {
        if (!replied.compareAndSet(false, true)) return false
        result?.error(error)
        return true
    }
}
