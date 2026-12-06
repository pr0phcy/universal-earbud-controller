package io.github.ekansh116.uec.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LatencyInstrumentationTest {

    @Test
    fun `computes avg, p50, p90, p95, p99, and max accurately across samples`() {
        val valuesNs = (1..100).map { it * 1_000_000L } // 1ms .. 100ms
        val stats = LatencyMetricStats.fromNanos(valuesNs)

        assertEquals(100, stats.sampleCount)
        assertEquals(50.5, stats.avgMs, 0.001)
        assertEquals(50.0, stats.p50Ms, 0.001)
        assertEquals(90.0, stats.p90Ms, 0.001)
        assertEquals(95.0, stats.p95Ms, 0.001)
        assertEquals(99.0, stats.p99Ms, 0.001)
        assertEquals(100.0, stats.maxMs, 0.001)
    }

    @Test
    fun `separates queue wait, executor scheduling, dispatch IPC, and OS execution across all 10 stages`() {
        val trace = LatencyTrace(
            traceId = 7L,
            actionLabel = "Scroll Down",
            configuredDurationMs = 100L,
            isAsyncGesture = true,
            frameworkEventTimeMs = 5_000L,
            eventReceivedUptimeMs = 5_014L,
            eventReceivedNs = 10_000_000L,
            eventNormalizedNs = 10_200_000L,
            actionResolvedNs = 10_350_000L,
            executorScheduledNs = 10_400_000L,
            executorReceivedNs = 10_480_000L,
            gestureEnqueuedNs = 10_530_000L,
            nextQueuedStartedNs = 50_530_000L,
            gestureRequestedNs = 50_650_000L,
            dispatchSubmittedNs = 51_150_000L,
            gestureCallbackBeginsNs = 163_150_000L,
            gestureCompletedNs = 163_450_000L,
        )

        val sample = trace.toSample("Completed")
        assertEquals(14L, sample.frameworkDispatchToUecMs)
        assertEquals(200_000L, sample.receiveToNormalizeNs)
        assertEquals(150_000L, sample.normalizeToResolveNs)
        assertEquals(50_000L, sample.resolveToExecutorNs)
        assertEquals(80_000L, sample.executorSchedulingNs)
        assertEquals(480_000L, sample.eventToExecutorNs)
        assertEquals(50_000L, sample.executorToQueueNs)
        assertEquals(40_000_000L, sample.gestureQueueWaitNs)
        assertEquals(120_000L, sample.strokeBuildNs)
        assertEquals(500_000L, sample.dispatchIpcNs)
        assertEquals(650_000L, sample.appDispatchOverheadNs)
        assertEquals(1_150_000L, sample.activeEventToDispatchNs)
        assertEquals(41_150_000L, sample.eventToDispatchNs)
        assertEquals(112_000_000L, sample.gestureExecutionNs)
        assertEquals(12_000_000L, sample.osSchedulingOverheadNs)
        assertEquals(300_000L, sample.callbackCompletionNs)
        assertEquals(153_450_000L, sample.eventToCompletionNs)

        val repo = LatencyMetricsRepository(maxSamples = 5)
        repo.record(sample)

        val snap = repo.snapshot.value
        assertEquals(1L, snap.totalCompletedTraces)
        assertNotNull(snap.latestSample)
        assertEquals(0.48, snap.eventToExecutor.p50Ms, 0.001)
        assertEquals(0.08, snap.executorScheduling.p50Ms, 0.001)
        assertEquals(40.0, snap.gestureQueueWait.p50Ms, 0.001)
        assertEquals(1.15, snap.activeEventToDispatch.p50Ms, 0.001)
        assertEquals(41.15, snap.eventToDispatch.p50Ms, 0.001)
        assertEquals(112.0, snap.gestureExecution.p50Ms, 0.001)
        assertEquals(153.45, snap.eventToCompletion.p50Ms, 0.001)
        assertEquals(112.0, snap.gestureExecution.p90Ms, 0.001)
        assertEquals(112.0, snap.gestureExecution.p99Ms, 0.001)

        val summary = repo.formatReportSummary()
        assertTrue(summary.contains("Excludes pre-callback Bluetooth radio/stack transit"))
        assertTrue(summary.contains("Dispatch Latency"))
        assertTrue(summary.contains("Gesture Queue Wait:"))
        assertTrue(summary.contains("OS Gesture Execution:"))
        assertTrue(summary.contains("Event-to-Completion:"))
        assertTrue(summary.contains("Latest Trace [id=7] Scroll Down (Completed):"))
    }
}
