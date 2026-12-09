package io.github.ekansh116.uec.diagnostics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class CaptureEventStats(
    val eventsReceivedCount: Long = 0L,
    val lastReceivedEventSummary: String? = null,
    val lastReceivedEventTimeMs: Long? = null,
    val lastReceivedSource: EventSource? = null,
)

/**
 * Thread-safe bounded diagnostic event store shared across probes and the UI.
 * Events are stored newest-first for live display and formatted oldest-first in reports.
 */
class EventLogRepository(
    private val maxEntries: Int = DEFAULT_CAPACITY,
    private val wallClock: () -> Long = { System.currentTimeMillis() },
    private val monotonicClock: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {
    private val lock = Any()
    private val nextId = AtomicLong(1L)
    private val eventBuffer = ArrayDeque<DiagnosticEvent>(maxEntries)
    private var lastMonotonicMs: Long? = null

    private val _events = MutableStateFlow<List<DiagnosticEvent>>(emptyList())
    val events: StateFlow<List<DiagnosticEvent>> = _events.asStateFlow()

    private val _captureStats = MutableStateFlow(CaptureEventStats())
    val captureStats: StateFlow<CaptureEventStats> = _captureStats.asStateFlow()

    fun record(
        source: EventSource,
        summary: String,
        details: String = "",
        keyMetadata: KeyEventMetadata? = null,
        isSynthetic: Boolean = source == EventSource.SYNTHETIC_TEST,
    ): DiagnosticEvent {
        return synchronized(lock) {
            val wallMs = wallClock()
            val monoMs = monotonicClock()
            val delta = lastMonotonicMs?.let { (monoMs - it).coerceAtLeast(0L) }
            lastMonotonicMs = monoMs

            val created = DiagnosticEvent(
                id = nextId.getAndIncrement(),
                wallTimeMs = wallMs,
                monotonicTimeMs = monoMs,
                deltaFromPreviousMs = delta,
                source = source,
                summary = summary,
                details = details,
                keyMetadata = keyMetadata,
                isSynthetic = isSynthetic,
            )

            if (eventBuffer.size >= maxEntries) {
                eventBuffer.removeLast()
            }
            eventBuffer.addFirst(created)
            _events.value = eventBuffer.toList()

            if (!isSynthetic && source.isCapturedInput) {
                val prev = _captureStats.value
                _captureStats.value = CaptureEventStats(
                    eventsReceivedCount = prev.eventsReceivedCount + 1L,
                    lastReceivedEventSummary = summary,
                    lastReceivedEventTimeMs = wallMs,
                    lastReceivedSource = source,
                )
            }

            created
        }
    }

    fun clear() {
        synchronized(lock) {
            lastMonotonicMs = null
            eventBuffer.clear()
            _events.value = emptyList()
            _captureStats.value = CaptureEventStats()
        }
    }

    fun buildDiagnosticReport(
        env: DeviceEnvironmentInfo,
        connectedAudioSummary: String,
        sessionStatusSummary: String,
        foregroundCaptureSummary: String,
        latencySummaryText: String? = null,
        activeProfileSummary: String? = null,
    ): String {
        val snapshot = _events.value.asReversed()
        val stats = _captureStats.value
        val zoneId = ZoneId.systemDefault()

        return buildString {
            appendLine("=== Universal Earbud Controller — Diagnostic Report ===")
            appendLine("Device: ${env.manufacturer} ${env.model}")
            appendLine("Android: ${env.androidRelease} (API ${env.sdkInt})")
            appendLine("App Version: ${env.appVersion}")
            appendLine("Bluetooth Audio: $connectedAudioSummary")
            if (!activeProfileSummary.isNullOrBlank()) {
                appendLine("Active Profile: $activeProfileSummary")
            }
            appendLine("MediaSession Probe: $sessionStatusSummary")
            appendLine("Foreground Key Capture: $foregroundCaptureSummary")
            appendLine("Hardware/Input Events Received: ${stats.eventsReceivedCount}")
            appendLine("Total Log Entries: ${snapshot.size}")
            appendLine()

            if (!latencySummaryText.isNullOrBlank()) {
                appendLine(latencySummaryText.trimEnd())
                appendLine()
            }

            if (snapshot.isEmpty()) {
                appendLine("(No events recorded)")
            } else {
                snapshot.forEach { event ->
                    val ts = REPORT_TIME_FORMATTER.format(Instant.ofEpochMilli(event.wallTimeMs).atZone(zoneId))
                    val deltaStr = event.deltaFromPreviousMs?.let { "+${it}ms" } ?: "+0ms"
                    val syntheticTag = if (event.isSynthetic) " [SYNTHETIC - NOT HARDWARE]" else ""
                    appendLine("[$ts | $deltaStr] ${event.source.label}$syntheticTag: ${event.summary}")
                    if (event.details.isNotBlank()) {
                        appendLine("  details: ${event.details}")
                    }
                    event.keyMetadata?.let { key ->
                        appendLine(
                            "  key: ${key.keyCodeLabel}(${key.keyCode}) " +
                                "action=${key.actionLabel}(${key.action}) " +
                                "repeat=${key.repeatCount} scan=${key.scanCode} " +
                                "devId=${key.deviceId} src=0x${key.source.toString(16)} " +
                                "flags=0x${key.flags.toString(16)}"
                        )
                    }
                }
            }
        }
    }

    companion object {
        const val DEFAULT_CAPACITY = 300
        private val REPORT_TIME_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.US)
        val shared: EventLogRepository by lazy { EventLogRepository() }
    }
}
