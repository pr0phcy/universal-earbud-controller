package io.github.ekansh116.uec.mapping

import android.util.Log
import android.view.KeyEvent
import io.github.ekansh116.uec.action.AccessibilityActionExecutor
import io.github.ekansh116.uec.action.ScrollExecutionStrategy
import io.github.ekansh116.uec.action.SwipeConfig
import io.github.ekansh116.uec.action.UecAction
import io.github.ekansh116.uec.diagnostics.EventLogRepository
import io.github.ekansh116.uec.diagnostics.EventSource
import io.github.ekansh116.uec.diagnostics.LatencyTrace
import io.github.ekansh116.uec.diagnostics.TraceIdGenerator
import io.github.ekansh116.uec.diagnostics.monotonicNanos
import io.github.ekansh116.uec.diagnostics.monotonicUptimeMillis
import io.github.ekansh116.uec.input.KeyEventFormatter

/**
 * Connects normalized earbud triggers from [InputNormalizer] to user-configured actions
 * in [MappingRepository] and dispatches them through [AccessibilityActionExecutor].
 *
 * Emits a unique `traceId` per incoming event so every step from raw `KeyEvent` through
 * mapping lookup and final gesture result can be correlated unambiguously.
 */
class GestureMappingEngine(
    private val inputNormalizer: InputNormalizer = InputNormalizer(),
    private val mappingRepository: MappingRepository,
    private val actionExecutor: AccessibilityActionExecutor = AccessibilityActionExecutor.shared,
    private val logRepository: EventLogRepository = EventLogRepository.shared,
    private val swipeConfigProvider: () -> SwipeConfig? = { null },
    private val diagnosticDispatcher: ((() -> Unit) -> Unit) = { it() },
    private val nanoClock: () -> Long = ::monotonicNanos,
    private val uptimeMillisClock: () -> Long = ::monotonicUptimeMillis,
    private val activeMappingProvider: () -> ActiveMappingSnapshot = {
        ActiveMappingSnapshot(configuration = mappingRepository.currentSnapshot())
    },
    private val onTriggerObserved: ((profileId: String?, trigger: NormalizedTrigger, rawKeyCode: Int?) -> Unit)? = null,
) {

    fun onMediaKeyEvent(
        event: KeyEvent,
        eventReceivedNs: Long = nanoClock(),
        eventReceivedUptimeMs: Long = uptimeMillisClock(),
    ): Boolean = onMediaKeyEvent(
        keyCode = event.keyCode,
        action = event.action,
        repeatCount = event.repeatCount,
        eventTimeMs = event.eventTime,
        deviceId = event.deviceId,
        source = event.source,
        eventReceivedNs = eventReceivedNs,
        eventReceivedUptimeMs = eventReceivedUptimeMs,
    )

    fun onMediaKeyEvent(
        keyCode: Int,
        action: Int,
        repeatCount: Int = 0,
        eventTimeMs: Long = 0L,
        deviceId: Int = -1,
        source: Int = 0,
        eventReceivedNs: Long = nanoClock(),
        eventReceivedUptimeMs: Long = uptimeMillisClock(),
    ): Boolean {
        val outcome = inputNormalizer.evaluateKeyEvent(keyCode, action, repeatCount)
        val normalizedNs = nanoClock()
        val traceId = TraceIdGenerator.nextId()

        return when (outcome) {
            is InputNormalizer.NormalizationOutcome.Dropped -> {
                diagnosticDispatcher {
                    logRawKeyInput(traceId, keyCode, action, repeatCount, eventTimeMs, deviceId, source)
                    traceLog(traceId, "NORMALIZED: DROPPED (${outcome.reason})")
                }
                false
            }
            is InputNormalizer.NormalizationOutcome.Accepted -> dispatchTrigger(
                traceId = traceId,
                trigger = outcome.trigger,
                rawKeyCode = keyCode,
                eventReceivedNs = eventReceivedNs,
                eventNormalizedNs = normalizedNs,
                frameworkEventTimeMs = eventTimeMs,
                eventReceivedUptimeMs = eventReceivedUptimeMs,
                logAccepted = {
                    val (keyLabel, actionLabel) = logRawKeyInput(
                        traceId,
                        keyCode,
                        action,
                        repeatCount,
                        eventTimeMs,
                        deviceId,
                        source,
                    )
                    traceLog(traceId, "NORMALIZED: ${outcome.trigger.name}")
                    logRepository.record(
                        source = EventSource.MAPPING_ENGINE,
                        summary = "[id=$traceId] Normalized: ${outcome.trigger.name}",
                        details = "raw=$keyLabel($keyCode) $actionLabel",
                    )
                },
            )
        }
    }

    fun onTransportCommand(
        trigger: NormalizedTrigger,
        eventReceivedNs: Long = nanoClock(),
    ): Boolean {
        val accepted = inputNormalizer.normalizeTransportTrigger(trigger)
        val normalizedNs = nanoClock()
        val traceId = TraceIdGenerator.nextId()

        if (accepted == null) {
            diagnosticDispatcher {
                traceLog(traceId, "RAW_INPUT: TRANSPORT_${trigger.name}")
                traceLog(traceId, "NORMALIZED: DROPPED (debounced transport ${trigger.name})")
            }
            return false
        }

        return dispatchTrigger(
            traceId = traceId,
            trigger = accepted,
            rawKeyCode = null,
            eventReceivedNs = eventReceivedNs,
            eventNormalizedNs = normalizedNs,
            logAccepted = {
                traceLog(traceId, "RAW_INPUT: TRANSPORT_${trigger.name}")
                traceLog(traceId, "NORMALIZED: ${accepted.name} (from transport callback)")
                logRepository.record(
                    source = EventSource.MAPPING_ENGINE,
                    summary = "[id=$traceId] Normalized: ${accepted.name} (transport)",
                )
            },
        )
    }

    private fun dispatchTrigger(
        traceId: Long,
        trigger: NormalizedTrigger,
        rawKeyCode: Int?,
        eventReceivedNs: Long,
        eventNormalizedNs: Long,
        frameworkEventTimeMs: Long = 0L,
        eventReceivedUptimeMs: Long = 0L,
        logAccepted: () -> Unit,
    ): Boolean {
        val activeSnapshot = activeMappingProvider()
        val config = activeSnapshot.configuration
        val mappedAction = if (config.isEnabled) config.actionFor(trigger) else null
        val uecAction = mappedAction
            ?.takeIf { it != MappedActionType.NONE }
            ?.toUecAction(swipeConfigProvider())
        val resolvedNs = nanoClock()

        diagnosticDispatcher {
            onTriggerObserved?.invoke(activeSnapshot.profileId, trigger, rawKeyCode)
            logAccepted()
            recordMappingResolution(traceId, trigger, activeSnapshot, mappedAction, uecAction != null)
        }

        if (uecAction == null) {
            return false
        }

        val trace = LatencyTrace(
            traceId = traceId,
            actionLabel = mappedAction.label,
            configuredDurationMs = configuredDurationMsFor(uecAction),
            isAsyncGesture = isAsyncAction(uecAction),
            frameworkEventTimeMs = frameworkEventTimeMs,
            eventReceivedUptimeMs = eventReceivedUptimeMs,
            eventReceivedNs = eventReceivedNs,
            eventNormalizedNs = eventNormalizedNs,
            actionResolvedNs = resolvedNs,
        )

        trace.markExecutorScheduled(nanoClock())
        actionExecutor.execute(
            action = uecAction,
            traceId = traceId,
            diagnosticDispatcher = diagnosticDispatcher,
            latencyTrace = trace,
        )
        return true
    }

    private fun configuredDurationMsFor(action: UecAction): Long = when (action) {
        is UecAction.Scroll -> if (action.strategy == ScrollExecutionStrategy.SEMANTIC_ONLY) 0L else action.swipeFallback.durationMs
        is UecAction.Swipe -> action.config.durationMs
        is UecAction.Tap -> action.durationMs
        is UecAction.GlobalNavigation -> 0L
    }

    private fun isAsyncAction(action: UecAction): Boolean = when (action) {
        is UecAction.Scroll -> action.strategy != ScrollExecutionStrategy.SEMANTIC_ONLY
        is UecAction.Swipe, is UecAction.Tap -> true
        is UecAction.GlobalNavigation -> false
    }

    private fun logRawKeyInput(
        traceId: Long,
        keyCode: Int,
        action: Int,
        repeatCount: Int,
        eventTimeMs: Long,
        deviceId: Int,
        source: Int,
    ): Pair<String, String> {
        val keyLabel = safeKeyCodeToString(keyCode)
        val actionLabel = KeyEventFormatter.actionToLabel(action)
        traceLog(
            traceId,
            "RAW_INPUT: $keyLabel($keyCode) action=$actionLabel($action) repeat=$repeatCount " +
                "eventTime=$eventTimeMs deviceId=$deviceId source=0x${source.toString(16)}",
        )
        return keyLabel to actionLabel
    }

    private fun recordMappingResolution(
        traceId: Long,
        trigger: NormalizedTrigger,
        activeSnapshot: ActiveMappingSnapshot,
        mappedAction: MappedActionType?,
        willExecute: Boolean,
    ) {
        val config = activeSnapshot.configuration
        val profilePrefix = activeSnapshot.profileName?.let { "profile='$it', " }.orEmpty()
        val mappingSnapshotText = NormalizedTrigger.entries.joinToString(", ") {
            "${it.name}->${config.actionFor(it).name}"
        }
        traceLog(traceId, "MAPPING: ${profilePrefix}enabled=${config.isEnabled} | [$mappingSnapshotText]")

        if (!config.isEnabled || mappedAction == null) {
            traceLog(traceId, "RESOLVED_ACTION: NONE (master switch disabled)")
            logRepository.record(
                source = EventSource.MAPPING_ENGINE,
                summary = "[id=$traceId] Resolved: Ignored (mapping disabled)",
                details = activeSnapshot.profileName?.let { "profile=$it" }.orEmpty(),
            )
            return
        }

        traceLog(traceId, "RESOLVED_ACTION: ${mappedAction.name} (${mappedAction.label})")
        if (!willExecute) {
            traceLog(traceId, "RESULT: NO_ACTION (${trigger.name} mapped to Disabled)")
            logRepository.record(
                source = EventSource.MAPPING_ENGINE,
                summary = "[id=$traceId] Resolved: ${trigger.name} -> Disabled (no action)",
                details = activeSnapshot.profileName?.let { "profile=$it" }.orEmpty(),
            )
            return
        }

        logRepository.record(
            source = EventSource.MAPPING_ENGINE,
            summary = "[id=$traceId] Resolved: ${trigger.name} -> ${mappedAction.label}",
            details = "${profilePrefix}config=[$mappingSnapshotText]",
        )
    }

    private fun safeKeyCodeToString(keyCode: Int): String = try {
        KeyEvent.keyCodeToString(keyCode)
    } catch (_: RuntimeException) {
        "KEYCODE($keyCode)"
    }

    private fun traceLog(traceId: Long, line: String) {
        try {
            Log.i(TAG, "[UEC_TRACE][id=$traceId] $line")
        } catch (_: RuntimeException) {
            // Android Log stub in pure JVM unit tests.
        }
    }

    companion object {
        private const val TAG = "UEC_TRACE"
    }
}
