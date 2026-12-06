package io.github.ekansh116.uec.action

import android.util.Log
import io.github.ekansh116.uec.diagnostics.EventLogRepository
import io.github.ekansh116.uec.diagnostics.EventSource
import io.github.ekansh116.uec.diagnostics.LatencyMetricsRepository
import io.github.ekansh116.uec.diagnostics.LatencyTrace
import io.github.ekansh116.uec.diagnostics.TraceIdGenerator
import io.github.ekansh116.uec.diagnostics.monotonicNanos
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bridge implemented by [io.github.ekansh116.uec.accessibility.UecAccessibilityService] so
 * [AccessibilityActionExecutor] stays decoupled from Android framework lifecycle classes
 * and can be unit-tested in isolation.
 */
interface AccessibilityActionHost {
    val tracesGestureDirectly: Boolean
        get() = false

    fun performSemanticScroll(direction: Direction): ActionExecutionResult
    fun dispatchSwipe(fingerDirection: Direction, config: SwipeConfig, onDone: (ActionExecutionResult) -> Unit)
    fun dispatchTap(xFraction: Float, yFraction: Float, durationMs: Long, onDone: (ActionExecutionResult) -> Unit)
    fun performGlobalNavigation(globalActionId: Int, label: String): ActionExecutionResult

    fun dispatchSwipe(
        fingerDirection: Direction,
        config: SwipeConfig,
        trace: LatencyTrace?,
        onDone: (ActionExecutionResult) -> Unit,
    ) = dispatchSwipe(fingerDirection, config, onDone)

    fun dispatchTap(
        xFraction: Float,
        yFraction: Float,
        durationMs: Long,
        trace: LatencyTrace?,
        onDone: (ActionExecutionResult) -> Unit,
    ) = dispatchTap(xFraction, yFraction, durationMs, onDone)
}

data class AccessibilityEngineState(
    val isServiceEnabledInSettings: Boolean = false,
    val isServiceConnected: Boolean = false,
    val foregroundPackage: String? = null,
    val foregroundWindowClass: String? = null,
    val lastExternalPackage: String? = null,
    val isGestureInFlight: Boolean = false,
    val lastResultLabel: String = "Not executed yet",
    val lastResultMethod: ExecutionMethod = ExecutionMethod.NONE,
    val lastResultTimeMs: Long? = null,
)

/**
 * Reusable action execution coordinator shared between the engineering test UI and the
 * earbud mapping engine. Preserves unique `traceId` correlation across async gesture callbacks.
 */
class AccessibilityActionExecutor(
    private val logRepository: EventLogRepository = EventLogRepository.shared,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val latencyRepository: LatencyMetricsRepository = LatencyMetricsRepository.shared,
    private val nanoClock: () -> Long = ::monotonicNanos,
) {
    private val _state = MutableStateFlow(AccessibilityEngineState())
    val state: StateFlow<AccessibilityEngineState> = _state.asStateFlow()

    private val inFlightCount = AtomicInteger(0)

    @Volatile
    private var host: AccessibilityActionHost? = null

    fun attachHost(actionHost: AccessibilityActionHost) {
        host = actionHost
        inFlightCount.set(0)
        _state.update {
            it.copy(
                isServiceConnected = true,
                isGestureInFlight = false,
            )
        }
        safeLog("[A11Y_HOST] attachHost connected=true")
    }

    fun detachHost(actionHost: AccessibilityActionHost? = null) {
        if (actionHost != null && host !== actionHost) return
        host = null
        inFlightCount.set(0)
        _state.update {
            it.copy(
                isServiceConnected = false,
                isGestureInFlight = false,
                foregroundPackage = null,
                foregroundWindowClass = null,
            )
        }
        safeLog("[A11Y_HOST] detachHost connected=false")
    }

    fun updateSettingsEnabled(enabled: Boolean) {
        _state.update { it.copy(isServiceEnabledInSettings = enabled) }
    }

    fun updateGestureInFlight(inFlight: Boolean) {
        if (!inFlight) {
            inFlightCount.set(0)
            _state.update { it.copy(isGestureInFlight = false) }
        } else {
            inFlightCount.compareAndSet(0, 1)
            _state.update { it.copy(isGestureInFlight = true) }
        }
    }

    private fun incrementInFlight() {
        val count = inFlightCount.incrementAndGet()
        if (count == 1) {
            _state.update { it.copy(isGestureInFlight = true) }
        }
    }

    private fun decrementInFlight() {
        val remaining = inFlightCount.updateAndGet { current ->
            if (current > 0) current - 1 else 0
        }
        if (remaining == 0) {
            _state.update { it.copy(isGestureInFlight = false) }
        }
    }

    fun updateForegroundWindow(
        packageName: String,
        className: String?,
        ownPackageName: String,
        diagnosticDispatcher: ((() -> Unit) -> Unit) = { it() },
    ) {
        var packageChanged = false
        _state.update { prev ->
            val updatedExternal = if (packageName != ownPackageName && !isTransientSystemPackage(packageName)) {
                packageName
            } else {
                prev.lastExternalPackage
            }
            packageChanged = packageName != prev.foregroundPackage
            prev.copy(
                foregroundPackage = packageName,
                foregroundWindowClass = className ?: prev.foregroundWindowClass,
                lastExternalPackage = updatedExternal,
            )
        }
        if (packageChanged) {
            diagnosticDispatcher {
                safeLog("[WINDOW] Foreground app=$packageName class=$className")
                logRepository.record(
                    source = EventSource.ACCESSIBILITY_WINDOW,
                    summary = "Foreground app: $packageName",
                    details = className?.let { "windowClass=$it" }.orEmpty(),
                )
            }
        }
    }

    fun execute(
        action: UecAction,
        traceId: Long? = null,
        diagnosticDispatcher: ((() -> Unit) -> Unit) = { it() },
        latencyTrace: LatencyTrace? = null,
        onComplete: ((ActionExecutionResult) -> Unit)? = null,
    ) {
        val executorNs = nanoClock()
        val resolvedTraceId = traceId ?: latencyTrace?.traceId ?: TraceIdGenerator.nextId()
        val trace = latencyTrace ?: createStandaloneTrace(resolvedTraceId, action, executorNs)
        trace.markExecutorScheduled(executorNs)
        trace.markExecutorReceived(executorNs)

        val snapshot = _state.value
        val currentHost = host

        if (currentHost == null) {
            val now = nanoClock()
            trace.markGestureEnqueued(now)
            trace.markNextQueuedStarted(now)
            trace.markGestureRequested(now)
            trace.markDispatchSubmitted(now)
            trace.markGestureCallbackBegins(now)
            val unavailable = ActionExecutionResult.Unavailable(
                "UecAccessibilityService is not connected. Enable it in Android Accessibility Settings."
            )
            trace.markGestureCompleted(nanoClock())
            val sample = trace.toSample("Unavailable")
            diagnosticDispatcher {
                recordRequest(resolvedTraceId, snapshot, hostAttached = false, action)
                recordResult(resolvedTraceId, action, unavailable)
                recordLatencySample(sample)
            }
            onComplete?.invoke(unavailable)
            return
        }

        when (action) {
            is UecAction.Scroll -> executeScroll(
                traceId = resolvedTraceId,
                snapshot = snapshot,
                currentHost = currentHost,
                action = action,
                trace = trace,
                diagnosticDispatcher = diagnosticDispatcher,
                onComplete = onComplete,
            )
            is UecAction.Swipe -> {
                diagnosticDispatcher {
                    recordRequest(
                        resolvedTraceId,
                        snapshot,
                        hostAttached = true,
                        action,
                        dispatchLine = "DISPATCH: Swipe(finger=${action.fingerDirection}, dist=${action.config.distanceFraction}, dur=${action.config.durationMs}ms)",
                    )
                }
                dispatchSwipeAction(
                    traceId = resolvedTraceId,
                    currentHost = currentHost,
                    fingerDirection = action.fingerDirection,
                    config = action.config,
                    action = action,
                    trace = trace,
                    diagnosticDispatcher = diagnosticDispatcher,
                    onComplete = onComplete,
                )
            }
            is UecAction.Tap -> {
                diagnosticDispatcher {
                    recordRequest(
                        resolvedTraceId,
                        snapshot,
                        hostAttached = true,
                        action,
                        dispatchLine = "DISPATCH: Tap(${action.xFraction}, ${action.yFraction}, ${action.durationMs}ms)",
                    )
                }
                dispatchAsyncAction(
                    traceId = resolvedTraceId,
                    currentHost = currentHost,
                    action = action,
                    trace = trace,
                    diagnosticDispatcher = diagnosticDispatcher,
                    onComplete = onComplete,
                ) { callback ->
                    currentHost.dispatchTap(action.xFraction, action.yFraction, action.durationMs, trace, callback)
                }
            }
            is UecAction.GlobalNavigation -> {
                diagnosticDispatcher {
                    recordRequest(
                        resolvedTraceId,
                        snapshot,
                        hostAttached = true,
                        action,
                        dispatchLine = "DISPATCH: GlobalNavigation(${action.label})",
                    )
                }
                val reqNs = nanoClock()
                trace.markGestureEnqueued(reqNs)
                trace.markGestureRequested(reqNs)
                val result = currentHost.performGlobalNavigation(action.globalActionId, action.label)
                val doneNs = nanoClock()
                trace.markDispatchSubmitted(doneNs)
                trace.markGestureCallbackBegins(doneNs)
                completeSyncAction(resolvedTraceId, action, result, trace, diagnosticDispatcher, onComplete)
            }
        }
    }

    private fun executeScroll(
        traceId: Long,
        snapshot: AccessibilityEngineState,
        currentHost: AccessibilityActionHost,
        action: UecAction.Scroll,
        trace: LatencyTrace,
        diagnosticDispatcher: ((() -> Unit) -> Unit),
        onComplete: ((ActionExecutionResult) -> Unit)?,
    ) {
        when (action.strategy) {
            ScrollExecutionStrategy.SEMANTIC_ONLY -> {
                diagnosticDispatcher {
                    recordRequest(traceId, snapshot, hostAttached = true, action)
                }
                val reqNs = nanoClock()
                trace.markGestureEnqueued(reqNs)
                trace.markGestureRequested(reqNs)
                val semanticResult = currentHost.performSemanticScroll(action.direction)
                val doneNs = nanoClock()
                trace.markDispatchSubmitted(doneNs)
                trace.markGestureCallbackBegins(doneNs)
                completeSyncAction(traceId, action, semanticResult, trace, diagnosticDispatcher, onComplete)
            }
            ScrollExecutionStrategy.GESTURE_ONLY -> {
                val swipeDir = action.direction.toSwipeDirectionForScroll()
                diagnosticDispatcher {
                    recordRequest(
                        traceId,
                        snapshot,
                        hostAttached = true,
                        action,
                        dispatchLine = "DISPATCH: GestureOnly Swipe(finger=$swipeDir for Scroll(${action.direction}))",
                    )
                }
                dispatchSwipeAction(
                    traceId = traceId,
                    currentHost = currentHost,
                    fingerDirection = swipeDir,
                    config = action.swipeFallback,
                    action = action,
                    trace = trace,
                    diagnosticDispatcher = diagnosticDispatcher,
                    onComplete = onComplete,
                )
            }
            ScrollExecutionStrategy.SEMANTIC_THEN_GESTURE -> {
                diagnosticDispatcher {
                    recordRequest(traceId, snapshot, hostAttached = true, action)
                }
                val preSemanticNs = nanoClock()
                val semanticResult = currentHost.performSemanticScroll(action.direction)
                if (semanticResult is ActionExecutionResult.Completed) {
                    val doneNs = nanoClock()
                    trace.markGestureEnqueued(preSemanticNs)
                    trace.markGestureRequested(preSemanticNs)
                    trace.markDispatchSubmitted(doneNs)
                    trace.markGestureCallbackBegins(doneNs)
                    completeSyncAction(traceId, action, semanticResult, trace, diagnosticDispatcher, onComplete)
                } else {
                    val fallbackReason = when (semanticResult) {
                        is ActionExecutionResult.Failed -> semanticResult.reason
                        is ActionExecutionResult.Cancelled -> semanticResult.reason
                        is ActionExecutionResult.Unavailable -> semanticResult.reason
                        is ActionExecutionResult.Completed -> ""
                    }
                    val swipeDir = action.direction.toSwipeDirectionForScroll()
                    diagnosticDispatcher {
                        logTrace(traceId, "SEMANTIC_SKIPPED: $fallbackReason -> FALLBACK_GESTURE: finger=$swipeDir")
                    }
                    dispatchAsyncAction(
                        traceId = traceId,
                        currentHost = currentHost,
                        action = action,
                        trace = trace,
                        diagnosticDispatcher = diagnosticDispatcher,
                        onComplete = onComplete,
                        transformResult = { gestureRes ->
                            when (gestureRes) {
                                is ActionExecutionResult.Completed -> gestureRes.copy(
                                    detail = "${gestureRes.detail} (fallback after semantic: $fallbackReason)"
                                )
                                else -> gestureRes
                            }
                        },
                    ) { callback ->
                        currentHost.dispatchSwipe(swipeDir, action.swipeFallback, trace, callback)
                    }
                }
            }
        }
    }

    private fun dispatchSwipeAction(
        traceId: Long,
        currentHost: AccessibilityActionHost,
        fingerDirection: Direction,
        config: SwipeConfig,
        action: UecAction,
        trace: LatencyTrace,
        diagnosticDispatcher: ((() -> Unit) -> Unit),
        onComplete: ((ActionExecutionResult) -> Unit)?,
    ) {
        dispatchAsyncAction(
            traceId = traceId,
            currentHost = currentHost,
            action = action,
            trace = trace,
            diagnosticDispatcher = diagnosticDispatcher,
            onComplete = onComplete,
        ) { callback ->
            currentHost.dispatchSwipe(fingerDirection, config, trace, callback)
        }
    }

    private fun dispatchAsyncAction(
        traceId: Long,
        currentHost: AccessibilityActionHost,
        action: UecAction,
        trace: LatencyTrace,
        diagnosticDispatcher: ((() -> Unit) -> Unit),
        onComplete: ((ActionExecutionResult) -> Unit)?,
        transformResult: (ActionExecutionResult) -> ActionExecutionResult = { it },
        dispatchCall: ((ActionExecutionResult) -> Unit) -> Unit,
    ) {
        incrementInFlight()
        val callbackHandled = AtomicBoolean(false)
        if (!currentHost.tracesGestureDirectly) {
            val reqNs = nanoClock()
            trace.markGestureEnqueued(reqNs)
            trace.markGestureRequested(reqNs)
        }
        dispatchCall { rawResult ->
            if (!callbackHandled.compareAndSet(false, true)) return@dispatchCall
            if (!currentHost.tracesGestureDirectly) {
                if (trace.dispatchSubmittedNs == 0L) {
                    trace.markDispatchSubmitted(nanoClock())
                }
            } else if (trace.dispatchSubmittedNs == 0L) {
                val now = nanoClock()
                trace.markGestureEnqueued(now)
                trace.markGestureRequested(now)
                trace.markDispatchSubmitted(now)
            }
            val finalResult = transformResult(rawResult)
            handleAsyncGestureResult(
                traceId = traceId,
                action = action,
                result = finalResult,
                rawResultForDetailLog = rawResult,
                trace = trace,
                diagnosticDispatcher = diagnosticDispatcher,
                onComplete = onComplete,
            )
        }
        if (!currentHost.tracesGestureDirectly && !callbackHandled.get()) {
            trace.markDispatchSubmitted(nanoClock())
        }
    }

    private fun completeSyncAction(
        traceId: Long,
        action: UecAction,
        result: ActionExecutionResult,
        trace: LatencyTrace,
        diagnosticDispatcher: ((() -> Unit) -> Unit),
        onComplete: ((ActionExecutionResult) -> Unit)?,
    ) {
        trace.markSynchronousExecution()
        onComplete?.invoke(result)
        trace.markGestureCompleted(nanoClock())
        val sample = trace.toSample(outcomeShortLabel(result))
        diagnosticDispatcher {
            logGestureDetail(traceId, result)
            recordResult(traceId, action, result)
            recordLatencySample(sample)
        }
    }

    private fun handleAsyncGestureResult(
        traceId: Long,
        action: UecAction,
        result: ActionExecutionResult,
        rawResultForDetailLog: ActionExecutionResult = result,
        trace: LatencyTrace,
        diagnosticDispatcher: ((() -> Unit) -> Unit),
        onComplete: ((ActionExecutionResult) -> Unit)?,
    ) {
        trace.markGestureCallbackBegins(nanoClock())
        decrementInFlight()
        onComplete?.invoke(result)
        trace.markGestureCompleted(nanoClock())
        val sample = trace.toSample(outcomeShortLabel(result))
        diagnosticDispatcher {
            logGestureDetail(traceId, rawResultForDetailLog)
            recordResult(traceId, action, result)
            recordLatencySample(sample)
        }
    }

    private fun createStandaloneTrace(traceId: Long, action: UecAction, startNs: Long): LatencyTrace {
        val (durationMs, isAsync) = when (action) {
            is UecAction.Scroll -> when (action.strategy) {
                ScrollExecutionStrategy.GESTURE_ONLY -> action.swipeFallback.durationMs to true
                ScrollExecutionStrategy.SEMANTIC_ONLY -> 0L to false
                ScrollExecutionStrategy.SEMANTIC_THEN_GESTURE -> action.swipeFallback.durationMs to true
            }
            is UecAction.Swipe -> action.config.durationMs to true
            is UecAction.Tap -> action.durationMs to true
            is UecAction.GlobalNavigation -> 0L to false
        }
        return LatencyTrace(
            traceId = traceId,
            actionLabel = formatActionLabel(action),
            configuredDurationMs = durationMs,
            isAsyncGesture = isAsync,
            eventReceivedNs = startNs,
            eventNormalizedNs = startNs,
            actionResolvedNs = startNs,
            executorReceivedNs = startNs,
        )
    }

    private fun recordLatencySample(sample: io.github.ekansh116.uec.diagnostics.LatencySample) {
        latencyRepository.record(sample)
        safeLog(LatencyMetricsRepository.formatTraceLogLine(sample), tag = LATENCY_TAG)
    }

    private fun recordRequest(
        traceId: Long,
        snapshot: AccessibilityEngineState,
        hostAttached: Boolean,
        action: UecAction,
        dispatchLine: String? = null,
    ) {
        val actionLabel = formatActionLabel(action)
        logTrace(
            traceId,
            "FOREGROUND_APP: ${snapshot.foregroundPackage ?: "<unknown>"} (lastExternal=${snapshot.lastExternalPackage ?: "<none>"}) | " +
                "A11Y_SERVICE: enabledInSettings=${snapshot.isServiceEnabledInSettings}, connected=${snapshot.isServiceConnected}, hostAttached=$hostAttached",
        )
        logTrace(traceId, "EXECUTOR_REQUEST: $actionLabel")
        logRepository.record(
            source = EventSource.ACCESSIBILITY_ACTION,
            summary = "[id=$traceId] Request: $actionLabel",
            details = "fg=${snapshot.foregroundPackage ?: "<unknown>"}, a11yConnected=${snapshot.isServiceConnected}",
        )
        if (dispatchLine != null) {
            logTrace(traceId, dispatchLine)
        }
    }

    private fun logGestureDetail(traceId: Long, result: ActionExecutionResult) {
        val line = when (result) {
            is ActionExecutionResult.Completed -> "GESTURE[${result.method.label}]: ${result.detail}"
            is ActionExecutionResult.Cancelled -> "GESTURE[${result.method.label}]: CANCELLED (${result.reason})"
            is ActionExecutionResult.Failed -> "GESTURE[${result.method.label}]: FAILED (${result.reason})"
            is ActionExecutionResult.Unavailable -> "GESTURE: UNAVAILABLE (${result.reason})"
        }
        logTrace(traceId, line)
    }

    private fun recordResult(traceId: Long, action: UecAction, result: ActionExecutionResult) {
        val actionLabel = formatActionLabel(action)
        val statusText = when (result) {
            is ActionExecutionResult.Completed -> "SUCCESS [${result.method.label}]: ${result.detail}"
            is ActionExecutionResult.Cancelled -> "CANCELLED [${result.method.label}]: ${result.reason}"
            is ActionExecutionResult.Failed -> "FAILED [${result.method.label}]: ${result.reason}"
            is ActionExecutionResult.Unavailable -> "Unavailable: ${result.reason}"
        }
        logTrace(traceId, "RESULT: $statusText")
        val nowMs = clock()
        _state.update {
            it.copy(
                lastResultLabel = "[id=$traceId] $actionLabel -> $statusText",
                lastResultMethod = result.method,
                lastResultTimeMs = nowMs,
            )
        }
        logRepository.record(
            source = EventSource.ACCESSIBILITY_ACTION,
            summary = "[id=$traceId] Result: $statusText",
            details = actionLabel,
        )
    }

    private fun outcomeShortLabel(result: ActionExecutionResult): String = when (result) {
        is ActionExecutionResult.Completed -> "Completed"
        is ActionExecutionResult.Cancelled -> "Cancelled"
        is ActionExecutionResult.Failed -> "Failed"
        is ActionExecutionResult.Unavailable -> "Unavailable"
    }

    private fun formatActionLabel(action: UecAction): String = when (action) {
        is UecAction.Scroll -> "Scroll(${action.direction.name}, ${action.strategy.name})"
        is UecAction.Swipe -> "Swipe(${action.fingerDirection.name})"
        is UecAction.Tap -> "Tap(${(action.xFraction * 100).toInt()}%, ${(action.yFraction * 100).toInt()}%)"
        is UecAction.GlobalNavigation -> "Global(${action.label})"
    }

    private fun isTransientSystemPackage(pkg: String): Boolean =
        pkg == "com.android.systemui" || pkg.contains("inputmethod")

    private fun logTrace(traceId: Long, line: String) {
        safeLog("[UEC_TRACE][id=$traceId] $line")
    }

    private fun safeLog(message: String, tag: String = TAG) {
        try {
            Log.i(tag, message)
        } catch (_: RuntimeException) {
            // Android Log stub in pure JVM unit tests.
        }
    }

    companion object {
        private const val TAG = "UEC_TRACE"
        private const val LATENCY_TAG = "UEC_LATENCY"
        val shared: AccessibilityActionExecutor by lazy { AccessibilityActionExecutor() }
    }
}
