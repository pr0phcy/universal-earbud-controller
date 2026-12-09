package io.github.ekansh116.uec.profile

import io.github.ekansh116.uec.mapping.MappedActionType
import io.github.ekansh116.uec.mapping.MappingConfiguration
import io.github.ekansh116.uec.mapping.NormalizedTrigger

/**
 * Hardware observation status for a [NormalizedTrigger] on a device profile.
 *
 * Must only transition to [DETECTED] when an actual device input event (e.g. a real
 * MediaSession `KeyEvent` or transport callback) has been observed. Never inferred from
 * Bluetooth device names, audio profile types, or advertised metadata.
 */
enum class ObservedSupportState(val label: String) {
    UNKNOWN("Unknown"),
    DETECTED("Detected"),
}

/**
 * Combined UI/diagnostic classification distinguishing observed support from user assignment.
 */
enum class CapabilityClassification(val label: String) {
    /** Actual device input event has been observed at runtime. */
    DETECTED("Detected"),
    /** User assigned an action, but hardware event support has not yet been observed. */
    CONFIGURED("Configured"),
    /** Neither observed from hardware input nor assigned an action by the user. */
    UNKNOWN("Unknown"),
}

/**
 * Observed capability record for a single [NormalizedTrigger].
 */
data class TriggerCapabilityRecord(
    val supportState: ObservedSupportState = ObservedSupportState.UNKNOWN,
    val firstObservedAtMs: Long? = null,
    val lastObservedAtMs: Long? = null,
    val observationCount: Long = 0L,
    val observedKeyCodes: Set<Int> = emptySet(),
) {
    fun withObservation(rawKeyCode: Int?, observedAtMs: Long): TriggerCapabilityRecord {
        val updatedKeyCodes = if (rawKeyCode != null && rawKeyCode > 0) {
            observedKeyCodes + rawKeyCode
        } else {
            observedKeyCodes
        }
        return TriggerCapabilityRecord(
            supportState = ObservedSupportState.DETECTED,
            firstObservedAtMs = firstObservedAtMs ?: observedAtMs,
            lastObservedAtMs = observedAtMs,
            observationCount = observationCount + 1L,
            observedKeyCodes = updatedKeyCodes,
        )
    }
}

/**
 * Combined, read-only view pairing observed hardware support with user-configured action
 * without merging their underlying storage models.
 */
data class TriggerCapabilityStatus(
    val trigger: NormalizedTrigger,
    val observedSupport: ObservedSupportState,
    val mappedAction: MappedActionType,
    val observationCount: Long = 0L,
    val lastObservedAtMs: Long? = null,
    val observedKeyCodes: Set<Int> = emptySet(),
) {
    val isDetected: Boolean
        get() = observedSupport == ObservedSupportState.DETECTED

    val isUnknown: Boolean
        get() = observedSupport == ObservedSupportState.UNKNOWN

    val isConfigured: Boolean
        get() = mappedAction != MappedActionType.NONE

    val classification: CapabilityClassification
        get() = when {
            isDetected -> CapabilityClassification.DETECTED
            isConfigured -> CapabilityClassification.CONFIGURED
            else -> CapabilityClassification.UNKNOWN
        }
}

/**
 * Isolated observed capability snapshot for a device profile.
 * Kept separate from [DeviceIdentityReference] and [MappingConfiguration].
 */
data class DeviceCapabilities(
    val triggers: Map<NormalizedTrigger, TriggerCapabilityRecord> = emptyMap(),
) {
    fun recordFor(trigger: NormalizedTrigger): TriggerCapabilityRecord =
        triggers[trigger] ?: TriggerCapabilityRecord()

    fun withObservedInput(
        trigger: NormalizedTrigger,
        rawKeyCode: Int? = null,
        observedAtMs: Long,
    ): DeviceCapabilities {
        val updatedRecord = recordFor(trigger).withObservation(rawKeyCode, observedAtMs)
        return DeviceCapabilities(
            triggers = triggers.toMutableMap().apply {
                put(trigger, updatedRecord)
            },
        )
    }

    fun detectedTriggers(): Set<NormalizedTrigger> =
        triggers.filterValues { it.supportState == ObservedSupportState.DETECTED }.keys

    fun detectedCount(): Int =
        triggers.values.count { it.supportState == ObservedSupportState.DETECTED }

    fun resolveStatuses(mappingConfig: MappingConfiguration): List<TriggerCapabilityStatus> =
        NormalizedTrigger.entries.map { trigger ->
            val rec = recordFor(trigger)
            TriggerCapabilityStatus(
                trigger = trigger,
                observedSupport = rec.supportState,
                mappedAction = mappingConfig.actionFor(trigger),
                observationCount = rec.observationCount,
                lastObservedAtMs = rec.lastObservedAtMs,
                observedKeyCodes = rec.observedKeyCodes,
            )
        }

    fun summaryLine(mappingConfig: MappingConfiguration): String =
        resolveStatuses(mappingConfig).joinToString(", ") { status ->
            val suffix = if (status.isDetected && status.isConfigured) {
                "Detected+${status.mappedAction.label}"
            } else if (status.isDetected) {
                "Detected(Unmapped)"
            } else if (status.isConfigured) {
                "Configured(${status.mappedAction.label})"
            } else {
                "Unknown"
            }
            "${status.trigger.name}:$suffix"
        }

    companion object {
        fun empty(): DeviceCapabilities = DeviceCapabilities()
    }
}
