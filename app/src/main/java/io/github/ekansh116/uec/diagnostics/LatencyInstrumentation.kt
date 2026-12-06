package io.github.ekansh116.uec.diagnostics

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil

/**
 * Returns a monotonic nanosecond timestamp via [SystemClock.elapsedRealtimeNanos] on Android,
 * falling back to [System.nanoTime] when Android framework clocks are stubbed in JVM unit tests.
 */
internal fun monotonicNanos(): Long = try {
    val ns = SystemClock.elapsedRealtimeNanos()
    if (ns != 0L) ns else System.nanoTime()
} catch (_: RuntimeException) {
    System.nanoTime()
}

/**
 * Returns a monotonic uptime millisecond timestamp via [SystemClock.uptimeMillis] on Android
 * (same clock domain as [android.view.KeyEvent.getEventTime]), or `0L` in unmocked JVM tests.
 */
internal fun monotonicUptimeMillis(): Long = try {
    SystemClock.uptimeMillis()
} catch (_: RuntimeException) {
    0L
}

/**
 * Lightweight mutable trace carrying monotonic nanosecond timestamps across the 10-stage input
 * execution pipeline. Written sequentially along the execution path and converted into an
 * immutable [LatencySample] upon completion for off-thread aggregation.
 *
 * Scope boundary: timings cover UEC entry ([eventReceivedNs], inside MediaSession/test callback)
 * through UEC gesture-completion callback ([gestureCompletedNs]); they do not include external
 * Bluetooth radio/stack transport or target-app UI frame presentation latency.
 */
class LatencyTrace(
    val traceId: Long,
    val actionLabel: String,
    @Volatile var configuredDurationMs: Long = 0L,
    @Volatile var isAsyncGesture: Boolean = false,
    val frameworkEventTimeMs: Long = 0L,
    val eventReceivedUptimeMs: Long = 0L,
    @Volatile var eventReceivedNs: Long = 0L,
    @Volatile var eventNormalizedNs: Long = 0L,
    @Volatile var actionResolvedNs: Long = 0L,
    @Volatile var executorScheduledNs: Long = 0L,
    @Volatile var executorReceivedNs: Long = 0L,
    @Volatile var gestureEnqueuedNs: Long = 0L,
    @Volatile var nextQueuedStartedNs: Long = 0L,
    @Volatile var gestureRequestedNs: Long = 0L,
    @Volatile var dispatchSubmittedNs: Long = 0L,
    @Volatile var gestureCallbackBeginsNs: Long = 0L,
    @Volatile var gestureCompletedNs: Long = 0L,
) {
    val executorStartedNs: Long
        get() = executorReceivedNs

    fun markExecutorScheduled(ns: Long) {
        if (executorScheduledNs == 0L) executorScheduledNs = ns
    }

    fun markExecutorReceived(ns: Long) {
        if (executorReceivedNs == 0L) executorReceivedNs = ns
    }

    fun markExecutorStarted(ns: Long) = markExecutorReceived(ns)

    fun markGestureEnqueued(ns: Long) {
        if (gestureEnqueuedNs == 0L) gestureEnqueuedNs = ns
    }

    fun markNextQueuedStarted(ns: Long) {
        if (nextQueuedStartedNs == 0L) nextQueuedStartedNs = ns
    }

    fun markGestureRequested(ns: Long) {
        if (gestureRequestedNs == 0L) gestureRequestedNs = ns
    }

    fun markDispatchSubmitted(ns: Long) {
        if (dispatchSubmittedNs == 0L) dispatchSubmittedNs = ns
    }

    fun markGestureCallbackBegins(ns: Long) {
        if (gestureCallbackBeginsNs == 0L) gestureCallbackBeginsNs = ns
    }

    fun markGestureCompleted(ns: Long) {
        if (gestureCompletedNs == 0L) gestureCompletedNs = ns
    }

    fun markSynchronousExecution() {
        isAsyncGesture = false
        configuredDurationMs = 0L
    }

    fun toSample(outcomeLabel: String): LatencySample {
        val received = eventReceivedNs.takeIf { it > 0L }
            ?: executorScheduledNs.takeIf { it > 0L }
            ?: executorReceivedNs.takeIf { it > 0L }
            ?: gestureEnqueuedNs.takeIf { it > 0L }
            ?: gestureRequestedNs
        val normalized = eventNormalizedNs.takeIf { it >= received } ?: received
        val resolved = actionResolvedNs.takeIf { it >= normalized } ?: normalized
        val execScheduled = executorScheduledNs.takeIf { it >= resolved } ?: resolved
        val execStarted = executorReceivedNs.takeIf { it >= execScheduled } ?: execScheduled
        val enqueued = gestureEnqueuedNs.takeIf { it >= execStarted } ?: execStarted
        val dequeued = nextQueuedStartedNs.takeIf { it >= enqueued } ?: enqueued
        val requested = gestureRequestedNs.takeIf { it >= dequeued } ?: dequeued
        val submitted = dispatchSubmittedNs.takeIf { it >= requested } ?: requested
        val cbBegins = gestureCallbackBeginsNs.takeIf { it >= submitted } ?: submitted
        val completed = gestureCompletedNs.takeIf { it >= cbBegins } ?: cbBegins

        val queueWaitNs = (dequeued - enqueued).coerceAtLeast(0L)
        val strokeBuildNs = (requested - dequeued).coerceAtLeast(0L)
        val activeAppOverheadNs = ((enqueued - received) + strokeBuildNs).coerceAtLeast(0L)
        val dispatchIpcNs = (submitted - requested).coerceAtLeast(0L)
        val execDurationNs = if (isAsyncGesture) {
            (cbBegins - submitted).coerceAtLeast(0L)
        } else {
            (cbBegins - requested).coerceAtLeast(0L)
        }
        val configuredNs = configuredDurationMs.coerceAtLeast(0L) * 1_000_000L
        val osSchedulingOverheadNs = if (isAsyncGesture && configuredNs > 0L) {
            (execDurationNs - configuredNs).coerceAtLeast(0L)
        } else {
            0L
        }
        val fwDispatchToUecMs = if (frameworkEventTimeMs > 0L && eventReceivedUptimeMs >= frameworkEventTimeMs) {
            eventReceivedUptimeMs - frameworkEventTimeMs
        } else {
            -1L
        }

        return LatencySample(
            traceId = traceId,
            actionLabel = actionLabel,
            outcomeLabel = outcomeLabel,
            configuredDurationMs = configuredDurationMs,
            isAsyncGesture = isAsyncGesture,
            frameworkEventTimeMs = frameworkEventTimeMs,
            eventReceivedUptimeMs = eventReceivedUptimeMs,
            frameworkDispatchToUecMs = fwDispatchToUecMs,
            eventReceivedNs = received,
            eventNormalizedNs = normalized,
            actionResolvedNs = resolved,
            executorScheduledNs = execScheduled,
            executorReceivedNs = execStarted,
            gestureEnqueuedNs = enqueued,
            nextQueuedStartedNs = dequeued,
            gestureRequestedNs = requested,
            dispatchSubmittedNs = submitted,
            gestureCallbackBeginsNs = cbBegins,
            gestureCompletedNs = completed,
            receiveToNormalizeNs = (normalized - received).coerceAtLeast(0L),
            normalizeToResolveNs = (resolved - normalized).coerceAtLeast(0L),
            resolveToExecutorNs = (execScheduled - resolved).coerceAtLeast(0L),
            executorSchedulingNs = (execStarted - execScheduled).coerceAtLeast(0L),
            eventToExecutorNs = (execStarted - received).coerceAtLeast(0L),
            executorToQueueNs = (enqueued - execStarted).coerceAtLeast(0L),
            gestureQueueWaitNs = queueWaitNs,
            strokeBuildNs = strokeBuildNs,
            executorToRequestNs = (requested - execStarted).coerceAtLeast(0L),
            dispatchIpcNs = dispatchIpcNs,
            appDispatchOverheadNs = activeAppOverheadNs,
            activeEventToDispatchNs = activeAppOverheadNs + dispatchIpcNs,
            eventToDispatchNs = (submitted - received).coerceAtLeast(0L),
            gestureExecutionNs = execDurationNs,
            osSchedulingOverheadNs = osSchedulingOverheadNs,
            callbackCompletionNs = (completed - cbBegins).coerceAtLeast(0L),
            eventToCompletionNs = (completed - received).coerceAtLeast(0L),
        )
    }
}

data class LatencySample(
    val traceId: Long,
    val actionLabel: String,
    val outcomeLabel: String,
    val configuredDurationMs: Long,
    val isAsyncGesture: Boolean,
    val frameworkEventTimeMs: Long = 0L,
    val eventReceivedUptimeMs: Long = 0L,
    val frameworkDispatchToUecMs: Long = -1L,
    val eventReceivedNs: Long,
    val eventNormalizedNs: Long,
    val actionResolvedNs: Long,
    val executorScheduledNs: Long,
    val executorReceivedNs: Long,
    val gestureEnqueuedNs: Long,
    val nextQueuedStartedNs: Long,
    val gestureRequestedNs: Long,
    val dispatchSubmittedNs: Long,
    val gestureCallbackBeginsNs: Long,
    val gestureCompletedNs: Long,
    val receiveToNormalizeNs: Long,
    val normalizeToResolveNs: Long,
    val resolveToExecutorNs: Long,
    val executorSchedulingNs: Long,
    val eventToExecutorNs: Long,
    val executorToQueueNs: Long,
    val gestureQueueWaitNs: Long,
    val strokeBuildNs: Long,
    val executorToRequestNs: Long,
    val dispatchIpcNs: Long,
    val appDispatchOverheadNs: Long,
    val activeEventToDispatchNs: Long,
    val eventToDispatchNs: Long,
    val gestureExecutionNs: Long,
    val osSchedulingOverheadNs: Long,
    val callbackCompletionNs: Long,
    val eventToCompletionNs: Long,
) {
    val executorStartedNs: Long
        get() = executorReceivedNs
}

data class LatencyMetricStats(
    val sampleCount: Int = 0,
    val avgMs: Double = 0.0,
    val p50Ms: Double = 0.0,
    val p90Ms: Double = 0.0,
    val p95Ms: Double = 0.0,
    val p99Ms: Double = 0.0,
    val maxMs: Double = 0.0,
) {
    companion object {
        fun fromNanos(valuesNs: List<Long>): LatencyMetricStats {
            if (valuesNs.isEmpty()) return LatencyMetricStats()
            val sorted = valuesNs.sorted()
            val n = sorted.size
            return LatencyMetricStats(
                sampleCount = n,
                avgMs = sorted.average() / NS_PER_MS,
                p50Ms = sorted[percentileIndex(n, 0.50)] / NS_PER_MS,
                p90Ms = sorted[percentileIndex(n, 0.90)] / NS_PER_MS,
                p95Ms = sorted[percentileIndex(n, 0.95)] / NS_PER_MS,
                p99Ms = sorted[percentileIndex(n, 0.99)] / NS_PER_MS,
                maxMs = sorted.last() / NS_PER_MS,
            )
        }

        private fun percentileIndex(size: Int, quantile: Double): Int =
            (ceil(quantile * size).toInt() - 1).coerceIn(0, size - 1)

        private const val NS_PER_MS = 1_000_000.0
    }
}

data class LatencySnapshot(
    val totalCompletedTraces: Long = 0L,
    val windowSize: Int = 0,
    val latestSample: LatencySample? = null,
    val eventToExecutor: LatencyMetricStats = LatencyMetricStats(),
    val executorScheduling: LatencyMetricStats = LatencyMetricStats(),
    val gestureQueueWait: LatencyMetricStats = LatencyMetricStats(),
    val appDispatchOverhead: LatencyMetricStats = LatencyMetricStats(),
    val dispatchIpc: LatencyMetricStats = LatencyMetricStats(),
    val activeEventToDispatch: LatencyMetricStats = LatencyMetricStats(),
    val eventToDispatch: LatencyMetricStats = LatencyMetricStats(),
    val gestureExecution: LatencyMetricStats = LatencyMetricStats(),
    val osSchedulingOverhead: LatencyMetricStats = LatencyMetricStats(),
    val eventToCompletion: LatencyMetricStats = LatencyMetricStats(),
)

/**
 * Bounded off-thread-friendly repository aggregating per-stage and end-to-end latency metrics.
 */
class LatencyMetricsRepository(
    private val maxSamples: Int = DEFAULT_CAPACITY,
) {
    private val lock = Any()
    private val samples = ArrayDeque<LatencySample>(maxSamples)
    private val totalCount = AtomicLong(0L)

    private val _snapshot = MutableStateFlow(LatencySnapshot())
    val snapshot: StateFlow<LatencySnapshot> = _snapshot.asStateFlow()

    fun record(sample: LatencySample) {
        synchronized(lock) {
            if (samples.size >= maxSamples) {
                samples.removeFirst()
            }
            samples.addLast(sample)
            val total = totalCount.incrementAndGet()
            val list = samples.toList()
            val asyncExecDurations = list.filter { it.isAsyncGesture }.map { it.gestureExecutionNs }
            val asyncOsOverheads = list.filter { it.isAsyncGesture }.map { it.osSchedulingOverheadNs }

            _snapshot.value = LatencySnapshot(
                totalCompletedTraces = total,
                windowSize = list.size,
                latestSample = sample,
                eventToExecutor = LatencyMetricStats.fromNanos(list.map { it.eventToExecutorNs }),
                executorScheduling = LatencyMetricStats.fromNanos(list.map { it.executorSchedulingNs }),
                gestureQueueWait = LatencyMetricStats.fromNanos(list.map { it.gestureQueueWaitNs }),
                appDispatchOverhead = LatencyMetricStats.fromNanos(list.map { it.appDispatchOverheadNs }),
                dispatchIpc = LatencyMetricStats.fromNanos(list.map { it.dispatchIpcNs }),
                activeEventToDispatch = LatencyMetricStats.fromNanos(list.map { it.activeEventToDispatchNs }),
                eventToDispatch = LatencyMetricStats.fromNanos(list.map { it.eventToDispatchNs }),
                gestureExecution = LatencyMetricStats.fromNanos(
                    if (asyncExecDurations.isNotEmpty()) asyncExecDurations else list.map { it.gestureExecutionNs }
                ),
                osSchedulingOverhead = LatencyMetricStats.fromNanos(asyncOsOverheads),
                eventToCompletion = LatencyMetricStats.fromNanos(list.map { it.eventToCompletionNs }),
            )
        }
    }

    fun clear() {
        synchronized(lock) {
            samples.clear()
            totalCount.set(0L)
            _snapshot.value = LatencySnapshot()
        }
    }

    fun formatReportSummary(): String {
        val snap = _snapshot.value
        if (snap.windowSize == 0) {
            return "Latency Metrics: (No completed action traces recorded)"
        }
        return buildString {
            appendLine("=== Pipeline Latency Telemetry (n=${snap.windowSize}, total=${snap.totalCompletedTraces}) ===")
            appendLine("Scope: UEC MediaSession/input callback entry -> AccessibilityService gesture callback completion")
            appendLine("       (Excludes pre-callback Bluetooth radio/stack transit & target-app frame rendering)")
            appendLine("Dispatch Latency (Media Event -> OS dispatchGesture() Returned):")
            appendLine("  Event->Executor:      ${formatStatsLine(snap.eventToExecutor)}")
            appendLine("  Executor Scheduling:  ${formatStatsLine(snap.executorScheduling)}")
            appendLine("  Active App Overhead:  ${formatStatsLine(snap.appDispatchOverhead)}")
            appendLine("  Gesture Queue Wait:   ${formatStatsLine(snap.gestureQueueWait)}")
            appendLine("  dispatchGesture IPC:  ${formatStatsLine(snap.dispatchIpc)}")
            appendLine("  Active Evt->Dispatch: ${formatStatsLine(snap.activeEventToDispatch)}")
            appendLine("  Total Evt->Dispatch:  ${formatStatsLine(snap.eventToDispatch)}")
            appendLine("Gesture Execution Duration (Separate from queue wait & dispatch latency):")
            appendLine("  OS Gesture Execution: ${formatStatsLine(snap.gestureExecution)}")
            appendLine("  OS Startup/CB Ovhd:   ${formatStatsLine(snap.osSchedulingOverhead)}")
            appendLine("UEC Event-to-Completion (Event Received -> Gesture Callback Completed):")
            appendLine("  Event-to-Completion:  ${formatStatsLine(snap.eventToCompletion)}")
            snap.latestSample?.let { s ->
                appendLine("Latest Trace [id=${s.traceId}] ${s.actionLabel} (${s.outcomeLabel}):")
                appendLine(
                    "  recv->norm=${formatMs(s.receiveToNormalizeNs)}, " +
                        "norm->resolve=${formatMs(s.normalizeToResolveNs)}, " +
                        "resolve->sched=${formatMs(s.resolveToExecutorNs)}, " +
                        "execSched=${formatMs(s.executorSchedulingNs)}, " +
                        "exec->queue=${formatMs(s.executorToQueueNs)}, " +
                        "queueWait=${formatMs(s.gestureQueueWaitNs)}, " +
                        "strokeBuild=${formatMs(s.strokeBuildNs)}, " +
                        "ipc=${formatMs(s.dispatchIpcNs)}, " +
                        "dispatchTotal=${formatMs(s.eventToDispatchNs)}, " +
                        "gestureExec=${formatMs(s.gestureExecutionNs)} (target=${s.configuredDurationMs}ms), " +
                        "cbFinish=${formatMs(s.callbackCompletionNs)}, " +
                        "evtToComp=${formatMs(s.eventToCompletionNs)}"
                )
            }
        }
    }

    companion object {
        const val DEFAULT_CAPACITY = 200
        val shared: LatencyMetricsRepository by lazy { LatencyMetricsRepository() }

        fun formatTraceLogLine(s: LatencySample): String =
            "[UEC_LATENCY][id=${s.traceId}] action=${s.actionLabel} (${s.outcomeLabel}) | " +
                (if (s.frameworkDispatchToUecMs >= 0L) {
                    "fwEventTimeMs=${s.frameworkEventTimeMs} (fwToUec=${s.frameworkDispatchToUecMs} ms) | "
                } else {
                    ""
                }) +
                "eventToExec=${formatMs(s.eventToExecutorNs)} " +
                "(execSched=${formatMs(s.executorSchedulingNs)}) | " +
                "eventToDispatch=${formatMs(s.eventToDispatchNs)} " +
                "(appOverhead=${formatMs(s.appDispatchOverheadNs)}, " +
                "queueWait=${formatMs(s.gestureQueueWaitNs)}, " +
                "ipc=${formatMs(s.dispatchIpcNs)}) | " +
                "gestureExec=${formatMs(s.gestureExecutionNs)} " +
                "(target=${s.configuredDurationMs}ms, osOverhead=${formatMs(s.osSchedulingOverheadNs)}) | " +
                "eventToCompletion=${formatMs(s.eventToCompletionNs)}"

        fun formatMs(ns: Long): String = String.format(Locale.US, "%.2f ms", ns / 1_000_000.0)

        fun formatMsValue(ms: Double): String = String.format(Locale.US, "%.2f ms", ms)

        private fun formatStatsLine(stats: LatencyMetricStats): String =
            "avg=${formatMsValue(stats.avgMs)}, p50=${formatMsValue(stats.p50Ms)}, " +
                "p90=${formatMsValue(stats.p90Ms)}, p95=${formatMsValue(stats.p95Ms)}, " +
                "p99=${formatMsValue(stats.p99Ms)}, max=${formatMsValue(stats.maxMs)}"
    }
}
