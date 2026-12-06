package io.github.ekansh116.uec.accessibility

import io.github.ekansh116.uec.action.ActionExecutionResult
import io.github.ekansh116.uec.action.Direction
import io.github.ekansh116.uec.action.ExecutionMethod
import io.github.ekansh116.uec.action.SwipeConfig
import io.github.ekansh116.uec.diagnostics.LatencyTrace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureExecutorTest {

    private class FakeDispatchBackend(
        var acceptDispatch: Boolean = true,
    ) : GestureExecutor.GestureDispatchBackend {
        var displayQueries = 0
        val dispatched = mutableListOf<DispatchedCall>()

        data class DispatchedCall(
            val spec: GestureExecutor.StrokeSpec,
            val trace: LatencyTrace?,
            val onCompleted: () -> Unit,
            val onCancelled: () -> Unit,
        )

        override fun resolveDisplaySizePacked(): Long {
            displayQueries++
            return GestureExecutor.packDisplaySize(1080, 2400)
        }

        override fun dispatchStroke(
            spec: GestureExecutor.StrokeSpec,
            trace: LatencyTrace?,
            nanoClock: () -> Long,
            onCompleted: () -> Unit,
            onCancelled: () -> Unit,
        ): Boolean {
            trace?.markGestureRequested(nanoClock())
            dispatched += DispatchedCall(
                spec = spec,
                trace = trace,
                onCompleted = {
                    trace?.markGestureCallbackBegins(nanoClock())
                    onCompleted()
                },
                onCancelled = {
                    trace?.markGestureCallbackBegins(nanoClock())
                    onCancelled()
                },
            )
            trace?.markDispatchSubmitted(nanoClock())
            return acceptDispatch
        }
    }

    @Test
    fun `queues rapid overlapping commands up to capacity and dispatches next before invoking callback`() {
        var nowNs = 1_000_000L
        val backend = FakeDispatchBackend()
        val executor = GestureExecutor(
            dispatchBackend = backend,
            scheduleDelayed = { _, _ -> },
            cancelDelayed = { },
            clearDelayed = { },
            nanoClock = {
                nowNs += 500_000L
                nowNs
            },
        )

        val results = mutableListOf<Pair<Int, ActionExecutionResult>>()
        val trace1 = LatencyTrace(1L, "Scroll Down", 100L, isAsyncGesture = true, eventReceivedNs = 1_000_000L)
        val trace2 = LatencyTrace(2L, "Scroll Down", 100L, isAsyncGesture = true, eventReceivedNs = 2_000_000L)
        val trace3 = LatencyTrace(3L, "Scroll Down", 100L, isAsyncGesture = true, eventReceivedNs = 3_000_000L)
        val trace4 = LatencyTrace(4L, "Scroll Down", 100L, isAsyncGesture = true, eventReceivedNs = 4_000_000L)

        val scrollCfg = SwipeConfig.forScroll()
        executor.dispatchSwipe(Direction.UP, scrollCfg, trace1) { results += 1 to it }
        executor.dispatchSwipe(Direction.UP, scrollCfg, trace2) { results += 2 to it }
        executor.dispatchSwipe(Direction.UP, scrollCfg, trace3) { results += 3 to it }
        // Fourth concurrent gesture exceeds MAX_PENDING_GESTURES (2) and is rejected gracefully.
        executor.dispatchSwipe(Direction.UP, scrollCfg, trace4) { results += 4 to it }

        assertEquals(1, backend.dispatched.size)
        assertEquals(1, results.size)
        assertEquals(4, results[0].first)
        assertTrue(results[0].second is ActionExecutionResult.Cancelled)

        // Completing gesture 1 immediately dispatches gesture 2 before gesture 1 callback runs.
        nowNs += 100_000_000L
        backend.dispatched[0].onCompleted()
        assertEquals(2, backend.dispatched.size)
        assertEquals(100L, backend.dispatched[1].spec.durationMs)

        // Completing gesture 2 immediately dispatches gesture 3.
        nowNs += 100_000_000L
        backend.dispatched[1].onCompleted()
        assertEquals(3, backend.dispatched.size)

        nowNs += 100_000_000L
        backend.dispatched[2].onCompleted()
        assertEquals(4, results.size)
        assertEquals(listOf(4, 1, 2, 3), results.map { it.first })
        assertTrue(results[1].second is ActionExecutionResult.Completed)
        assertTrue(trace1.gestureRequestedNs > 0L)
        assertTrue(trace1.dispatchSubmittedNs >= trace1.gestureRequestedNs)

        val sample1 = trace1.toSample("Completed")
        val sample2 = trace2.toSample("Completed")
        assertEquals(0L, sample1.gestureQueueWaitNs)
        assertTrue(sample2.gestureQueueWaitNs >= 100_000_000L)
        assertEquals(500_000L, sample2.dispatchIpcNs)
        assertTrue(sample2.gestureRequestedNs > sample1.gestureCallbackBeginsNs)
        assertEquals(100_500_000L, sample2.gestureExecutionNs)
    }

    @Test
    fun `reset cancels active and pending queued strokes exactly once without losing later dispatches`() {
        var nowNs = 10_000_000L
        val backend = FakeDispatchBackend()
        val scheduledWatchdogs = mutableListOf<Runnable>()
        val cancelledWatchdogs = mutableListOf<Runnable>()
        var clearCount = 0
        val executor = GestureExecutor(
            dispatchBackend = backend,
            scheduleDelayed = { runnable, _ -> scheduledWatchdogs += runnable },
            cancelDelayed = { runnable -> cancelledWatchdogs += runnable },
            clearDelayed = { clearCount++ },
            nanoClock = {
                nowNs += 500_000L
                nowNs
            },
        )

        val results = mutableListOf<Pair<Int, ActionExecutionResult>>()
        val activeTrace = LatencyTrace(10L, "Scroll Down", 100L, isAsyncGesture = true, eventReceivedNs = 10_000_000L)
        val pendingTrace = LatencyTrace(11L, "Scroll Up", 100L, isAsyncGesture = true, eventReceivedNs = 10_100_000L)
        val cfg = SwipeConfig.forScroll()

        executor.dispatchSwipe(Direction.UP, cfg, activeTrace) { results += 1 to it }
        executor.dispatchSwipe(Direction.DOWN, cfg, pendingTrace) { results += 2 to it }
        assertEquals(1, backend.dispatched.size)
        assertEquals(1, scheduledWatchdogs.size)

        executor.reset()

        assertEquals(2, results.size)
        assertEquals(listOf(1, 2), results.map { it.first })
        assertTrue(results.all { it.second is ActionExecutionResult.Cancelled })
        assertTrue(results.all { it.second.method == ExecutionMethod.DISPATCH_GESTURE })
        assertEquals(scheduledWatchdogs, cancelledWatchdogs)
        assertEquals(1, clearCount)
        assertTrue(activeTrace.gestureCallbackBeginsNs >= activeTrace.dispatchSubmittedNs)

        // Late OS callbacks or an already-fired watchdog for the reset active stroke must be ignored.
        scheduledWatchdogs[0].run()
        backend.dispatched[0].onCompleted()
        backend.dispatched[0].onCancelled()
        assertEquals(2, results.size)

        // Subsequent gestures after reset must enqueue, dispatch, and complete normally.
        val postResetResults = mutableListOf<ActionExecutionResult>()
        executor.dispatchSwipe(Direction.LEFT, cfg) { postResetResults += it }
        assertEquals(2, backend.dispatched.size)
        backend.dispatched[0].onCancelled() // Stale callback must not affect stroke #2.
        assertTrue(postResetResults.isEmpty())

        backend.dispatched[1].onCompleted()
        assertEquals(1, postResetResults.size)
        assertTrue(postResetResults[0] is ActionExecutionResult.Completed)
    }
}
