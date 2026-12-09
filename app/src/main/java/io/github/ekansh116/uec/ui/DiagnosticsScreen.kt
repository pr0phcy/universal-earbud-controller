package io.github.ekansh116.uec.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.ekansh116.uec.action.Direction
import io.github.ekansh116.uec.action.ScrollExecutionStrategy
import io.github.ekansh116.uec.action.SwipeConfig
import io.github.ekansh116.uec.diagnostics.DiagnosticEvent
import io.github.ekansh116.uec.diagnostics.EventSource
import io.github.ekansh116.uec.diagnostics.LatencyMetricStats
import io.github.ekansh116.uec.diagnostics.LatencyMetricsRepository
import io.github.ekansh116.uec.mapping.InputNormalizer
import io.github.ekansh116.uec.mapping.NormalizedTrigger
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private enum class DiagnosticLogFilter(val label: String) {
    ALL("All"),
    INPUTS("Inputs"),
    MAPPING_AND_ACTIONS("Actions"),
    BLUETOOTH("Bluetooth"),
    SYSTEM("System"),
}

@Composable
fun DiagnosticsScreen(
    state: DiagnosticUiState,
    onStartProbe: () -> Unit,
    onStopProbe: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onToggleForegroundKeyCapture: (Boolean) -> Unit,
    onSendSyntheticTest: () -> Unit,
    onSelectScrollStrategy: (ScrollExecutionStrategy) -> Unit,
    onChangeSwipeDistance: (Float) -> Unit,
    onChangeSwipeDuration: (Long) -> Unit,
    onToggleSwitchDelay: (Boolean) -> Unit,
    onTestScroll: (Direction) -> Unit,
    onTestSwipe: (Direction) -> Unit,
    onCopyReport: () -> Unit,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = UecPalette.current
    val probe = state.mediaProbe
    val a11y = state.accessibility
    val stats = state.captureStats
    val params = state.actionTest
    val latency = state.latency
    val timeFormatter = remember { DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.US) }
    val zoneId = remember { ZoneId.systemDefault() }
    val lastEventTime = remember(stats.lastReceivedEventTimeMs) {
        stats.lastReceivedEventTimeMs?.let {
            timeFormatter.format(Instant.ofEpochMilli(it).atZone(zoneId))
        } ?: "—"
    }

    var selectedFilter by rememberSaveable { mutableStateOf(DiagnosticLogFilter.ALL) }
    val filteredEvents = remember(state.events, selectedFilter) {
        when (selectedFilter) {
            DiagnosticLogFilter.ALL -> state.events
            DiagnosticLogFilter.INPUTS -> state.events.filter {
                it.source == EventSource.MEDIA_SESSION_BUTTON ||
                    it.source == EventSource.MEDIA_SESSION_TRANSPORT ||
                    it.source == EventSource.MEDIA_BUTTON_RECEIVER ||
                    it.source == EventSource.ACTIVITY_KEY_EVENT ||
                    it.source == EventSource.SYNTHETIC_TEST
            }
            DiagnosticLogFilter.MAPPING_AND_ACTIONS -> state.events.filter {
                it.source == EventSource.MAPPING_ENGINE ||
                    it.source == EventSource.ACCESSIBILITY_ACTION ||
                    it.source == EventSource.ACCESSIBILITY_WINDOW
            }
            DiagnosticLogFilter.BLUETOOTH -> state.events.filter {
                it.source == EventSource.BT_AUDIO_DEVICE ||
                    it.source == EventSource.HFP_VENDOR_AT ||
                    it.source == EventSource.BLE_GATT
            }
            DiagnosticLogFilter.SYSTEM -> state.events.filter { it.source == EventSource.SYSTEM_INFO }
        }
    }

    val latestNormalization = remember(state.events) {
        state.events.firstOrNull {
            it.source == EventSource.MAPPING_ENGINE && it.summary.contains("Normalized")
        }?.summary ?: "None recorded"
    }
    val latestResolution = remember(state.events) {
        state.events.firstOrNull {
            it.source == EventSource.MAPPING_ENGINE && it.summary.contains("Resolved")
        }?.summary ?: "None recorded"
    }
    val localScrollSamples = remember {
        (1..20).map { "Row #${it.toString().padStart(2, '0')} — local target for Scroll Up / Scroll Down checks" }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            horizontal = UecSpacing.md,
            vertical = UecSpacing.md,
        ),
        verticalArrangement = Arrangement.spacedBy(UecSpacing.sm),
    ) {
        // Export & Report Summary Bar
        item {
            EditorialContainer(subtleBackground = true) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(UecSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(UecSpacing.xs),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Diagnostic Report & Telemetry",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.inkPrimary,
                        )
                        Text(
                            text = "${stats.eventsReceivedCount} inputs • ${state.events.size} logs",
                            style = UecMonoLabelStyle,
                            color = palette.inkSecondary,
                        )
                    }
                    Text(
                        text = "${state.env.manufacturer} ${state.env.model} • Android ${state.env.androidRelease} (API ${state.env.sdkInt}) • v${state.env.appVersion}",
                        style = UecMonoLabelStyle,
                        color = palette.inkSecondary,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(UecSpacing.xs),
                    ) {
                        Button(
                            onClick = onCopyReport,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Copy Report", maxLines = 1, softWrap = false)
                        }
                        OutlinedButton(
                            onClick = onSendSyntheticTest,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Synthetic Test", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }

        // 1. Accessibility Status
        item {
            CollapsibleDiagnosticSection(
                title = "Accessibility Status",
                summaryValue = if (a11y.isServiceConnected) "connected" else "disconnected",
                tone = if (a11y.isServiceConnected) UecStatusTone.OPERATIONAL else UecStatusTone.ATTENTION,
                initiallyExpanded = true,
            ) {
                SpecKeyValueRow(
                    label = "Enabled in Settings",
                    value = if (a11y.isServiceEnabledInSettings) "Yes" else "No",
                    isMonospace = true,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Service Connected",
                    value = if (a11y.isServiceConnected) "Yes" else "No",
                    isMonospace = true,
                    tone = if (a11y.isServiceConnected) UecStatusTone.OPERATIONAL else UecStatusTone.ATTENTION,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Foreground Package",
                    value = a11y.foregroundPackage ?: "—",
                    isMonospace = true,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Last External App",
                    value = a11y.lastExternalPackage ?: "—",
                    isMonospace = true,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Gesture In Flight",
                    value = if (a11y.isGestureInFlight) "true" else "false",
                    isMonospace = true,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Last Result",
                    value = a11y.lastResultLabel,
                    isMonospace = true,
                )
                HairlineDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = UecSpacing.md, vertical = UecSpacing.xs),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onOpenAccessibilitySettings) {
                        Text("Open Accessibility Settings", color = palette.inkPrimary)
                    }
                }
            }
        }

        // 2. Bluetooth Status
        item {
            val routeCount = state.bluetooth.activeAudioRoutes.size
            CollapsibleDiagnosticSection(
                title = "Bluetooth Status",
                summaryValue = "$routeCount active route(s)",
                tone = if (routeCount > 0) UecStatusTone.OPERATIONAL else UecStatusTone.NEUTRAL,
                initiallyExpanded = false,
            ) {
                SpecKeyValueRow(
                    label = "Connect Permission",
                    value = if (state.bluetooth.hasBluetoothConnectPermission) "Granted" else "Missing",
                    isMonospace = true,
                    tone = if (state.bluetooth.hasBluetoothConnectPermission) UecStatusTone.OPERATIONAL else UecStatusTone.ATTENTION,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Audio Summary",
                    value = state.bluetooth.conciseAudioSummary(),
                    isMonospace = true,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Bonded Devices",
                    value = state.bluetooth.bondedDevices.size.toString(),
                    isMonospace = true,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "GATT Session",
                    value = state.gatt.targetDeviceAddress?.let { "$it (${state.gatt.connectionState})" } ?: "Idle",
                    isMonospace = true,
                )
            }
        }

        // 3. MediaSession Status
        item {
            val sessionTone = when {
                probe.lastError != null -> UecStatusTone.ERROR
                probe.captureRunning -> UecStatusTone.OPERATIONAL
                probe.serviceRunning -> UecStatusTone.ATTENTION
                else -> UecStatusTone.NEUTRAL
            }
            CollapsibleDiagnosticSection(
                title = "MediaSession Status",
                summaryValue = if (probe.captureRunning) probe.playbackStateLabel else "stopped",
                tone = sessionTone,
                initiallyExpanded = true,
            ) {
                SpecKeyValueRow("Service Running", probe.serviceRunning.toString(), isMonospace = true)
                HairlineDivider()
                SpecKeyValueRow("Session Created / Active", "${probe.sessionCreated} / ${probe.sessionActive}", isMonospace = true)
                HairlineDivider()
                SpecKeyValueRow("Callback Registered", probe.callbackRegistered.toString(), isMonospace = true)
                HairlineDivider()
                SpecKeyValueRow("Playback State", probe.playbackStateLabel, isMonospace = true)
                HairlineDivider()
                SpecKeyValueRow("Audio Mode", probe.compatibilityMode.name, isMonospace = true)
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Focus / SilentPCM / SysPlay",
                    value = "focus=${probe.hasAudioFocus} pcm=${probe.silentTrackActive} sys=${probe.systemPlaybackDetected}",
                    isMonospace = true,
                )
                probe.lastError?.let { err ->
                    HairlineDivider()
                    SpecKeyValueRow("Last Error", err, isMonospace = true, tone = UecStatusTone.ERROR)
                }
                HairlineDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = UecSpacing.md, vertical = UecSpacing.xs),
                    horizontalArrangement = Arrangement.End,
                ) {
                    OutlinedButton(
                        onClick = if (probe.serviceRunning) onStopProbe else onStartProbe,
                    ) {
                        Text(if (probe.serviceRunning) "Stop MediaSession Service" else "Start MediaSession Service")
                    }
                }
            }
        }

        // 4. Hardware / Input Events
        item {
            CollapsibleDiagnosticSection(
                title = "Hardware & Input Events",
                summaryValue = "${stats.eventsReceivedCount} received",
                tone = if (stats.eventsReceivedCount > 0L) UecStatusTone.OPERATIONAL else UecStatusTone.NEUTRAL,
                initiallyExpanded = false,
            ) {
                SpecKeyValueRow(
                    label = "Captured Inputs Count",
                    value = stats.eventsReceivedCount.toString(),
                    isMonospace = true,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Last Source",
                    value = stats.lastReceivedSource?.label ?: "None",
                    isMonospace = true,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Last Timestamp",
                    value = lastEventTime,
                    isMonospace = true,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Last Event Summary",
                    value = stats.lastReceivedEventSummary ?: "None",
                    isMonospace = true,
                )
                HairlineDivider()
                SettingsToggleRow(
                    title = "Foreground Key Capture",
                    subtitle = "Observe Activity.dispatchKeyEvent while UEC stays visible (volume & HID keys)",
                    checked = state.foregroundKeyCaptureEnabled,
                    onCheckedChange = onToggleForegroundKeyCapture,
                )
            }
        }

        // 5. Input Normalization
        item {
            CollapsibleDiagnosticSection(
                title = "Input Normalization",
                summaryValue = "${InputNormalizer.DEFAULT_DEBOUNCE_WINDOW_MS}ms gate",
                tone = UecStatusTone.NEUTRAL,
                initiallyExpanded = false,
            ) {
                SpecKeyValueRow(
                    label = "Press Qualification",
                    value = "ACTION_DOWN, repeatCount == 0",
                    isMonospace = true,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Debounce Window",
                    value = "${InputNormalizer.DEFAULT_DEBOUNCE_WINDOW_MS} ms (per trigger)",
                    isMonospace = true,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Normalized Triggers",
                    value = "NEXT, PREVIOUS, PLAY_PAUSE, PLAY_OR_PAUSE",
                    isMonospace = true,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Latest Normalized",
                    value = latestNormalization,
                    isMonospace = true,
                )
            }
        }

        // 6. Mapping Resolution
        item {
            val activeSnapshot = NormalizedTrigger.entries.joinToString(", ") {
                "${it.name}->${state.mappingConfig.actionFor(it).label}"
            }
            val capabilitySnapshot = state.activeCapabilities.summaryLine(state.mappingConfig)
            CollapsibleDiagnosticSection(
                title = "Mapping Resolution",
                summaryValue = if (state.mappingConfig.isEnabled) {
                    "${state.activeProfile.displayName} • active"
                } else {
                    "${state.activeProfile.displayName} • disabled"
                },
                tone = if (state.mappingConfig.isEnabled) UecStatusTone.OPERATIONAL else UecStatusTone.ATTENTION,
                initiallyExpanded = false,
            ) {
                SpecKeyValueRow(
                    label = "Active Profile",
                    value = "${state.activeProfile.displayName} (${state.selectionReason.label})",
                    isMonospace = true,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Profile ID / Identity",
                    value = "${state.activeProfile.id} | ${state.activeProfile.deviceIdentity?.displaySummary() ?: "fallback/unbound"}",
                    isMonospace = true,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Execution Enabled",
                    value = state.mappingConfig.isEnabled.toString(),
                    isMonospace = true,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Active Table",
                    value = activeSnapshot,
                    isMonospace = true,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Capabilities",
                    value = capabilitySnapshot,
                    isMonospace = true,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Latest Resolution",
                    value = latestResolution,
                    isMonospace = true,
                )
            }
        }

        // 6b. End-to-End Latency Telemetry
        item {
            val dispatchSummary = if (latency.windowSize > 0) {
                "dispatch ${LatencyMetricsRepository.formatMsValue(latency.eventToDispatch.p50Ms)} p50"
            } else {
                "no traces"
            }
            CollapsibleDiagnosticSection(
                title = "Latency Telemetry",
                summaryValue = dispatchSummary,
                tone = if (latency.windowSize > 0) UecStatusTone.OPERATIONAL else UecStatusTone.NEUTRAL,
                initiallyExpanded = true,
            ) {
                if (latency.windowSize == 0) {
                    SpecKeyValueRow(
                        label = "Status",
                        value = "Press an earbud button or run a test action to record monotonic timings",
                    )
                } else {
                    SpecKeyValueRow(
                        label = "Samples (window / total)",
                        value = "${latency.windowSize} / ${latency.totalCompletedTraces}",
                        isMonospace = true,
                    )
                    HairlineDivider()
                    SpecKeyValueRow(
                        label = "Event -> Executor",
                        value = formatMetricStats(latency.eventToExecutor),
                        isMonospace = true,
                    )
                    HairlineDivider()
                    SpecKeyValueRow(
                        label = "Executor Sched",
                        value = formatMetricStats(latency.executorScheduling),
                        isMonospace = true,
                    )
                    HairlineDivider()
                    SpecKeyValueRow(
                        label = "Active Evt -> Dispatch",
                        value = formatMetricStats(latency.activeEventToDispatch),
                        isMonospace = true,
                    )
                    HairlineDivider()
                    SpecKeyValueRow(
                        label = "Total Evt -> Dispatch",
                        value = formatMetricStats(latency.eventToDispatch),
                        isMonospace = true,
                    )
                    HairlineDivider()
                    SpecKeyValueRow(
                        label = "Active App Overhead",
                        value = formatMetricStats(latency.appDispatchOverhead),
                        isMonospace = true,
                    )
                    HairlineDivider()
                    SpecKeyValueRow(
                        label = "Gesture Queue Wait",
                        value = formatMetricStats(latency.gestureQueueWait),
                        isMonospace = true,
                    )
                    HairlineDivider()
                    SpecKeyValueRow(
                        label = "dispatchGesture() IPC",
                        value = formatMetricStats(latency.dispatchIpc),
                        isMonospace = true,
                    )
                    HairlineDivider()
                    SpecKeyValueRow(
                        label = "Gesture Execution (OS)",
                        value = formatMetricStats(latency.gestureExecution),
                        isMonospace = true,
                    )
                    HairlineDivider()
                    SpecKeyValueRow(
                        label = "OS Startup / CB Ovhd",
                        value = formatMetricStats(latency.osSchedulingOverhead),
                        isMonospace = true,
                    )
                    HairlineDivider()
                    SpecKeyValueRow(
                        label = "Evt -> Completion (UEC)",
                        value = formatMetricStats(latency.eventToCompletion),
                        isMonospace = true,
                    )
                    latency.latestSample?.let { latest ->
                        HairlineDivider()
                        SpecKeyValueRow(
                            label = "Latest [id=${latest.traceId}]",
                            value = "${latest.actionLabel} (${latest.outcomeLabel}) • " +
                                "dispatch=${LatencyMetricsRepository.formatMs(latest.eventToDispatchNs)}, " +
                                "qWait=${LatencyMetricsRepository.formatMs(latest.gestureQueueWaitNs)}, " +
                                "exec=${LatencyMetricsRepository.formatMs(latest.gestureExecutionNs)}, " +
                                "comp=${LatencyMetricsRepository.formatMs(latest.eventToCompletionNs)}",
                            isMonospace = true,
                        )
                        HairlineDivider()
                        SpecKeyValueRow(
                            label = "Stage Breakdown",
                            value = "norm=${LatencyMetricsRepository.formatMs(latest.receiveToNormalizeNs)}, " +
                                "resolve=${LatencyMetricsRepository.formatMs(latest.normalizeToResolveNs)}, " +
                                "sched=${LatencyMetricsRepository.formatMs(latest.executorSchedulingNs)}, " +
                                "qWait=${LatencyMetricsRepository.formatMs(latest.gestureQueueWaitNs)}, " +
                                "build=${LatencyMetricsRepository.formatMs(latest.strokeBuildNs)}, " +
                                "ipc=${LatencyMetricsRepository.formatMs(latest.dispatchIpcNs)}, " +
                                "cb=${LatencyMetricsRepository.formatMs(latest.callbackCompletionNs)}",
                            isMonospace = true,
                        )
                    }
                }
            }
        }

        // 7. Gesture Execution (Test Bench + Local Scroll Target)
        item {
            CollapsibleDiagnosticSection(
                title = "Gesture Execution",
                summaryValue = a11y.lastResultMethod.label,
                tone = if (a11y.isServiceConnected) UecStatusTone.OPERATIONAL else UecStatusTone.ATTENTION,
                initiallyExpanded = true,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(UecSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(UecSpacing.sm),
                ) {
                    Text(
                        text = "SCROLL STRATEGY",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkSecondary,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(UecSpacing.xs),
                    ) {
                        ScrollExecutionStrategy.entries.forEach { strategy ->
                            val label = when (strategy) {
                                ScrollExecutionStrategy.SEMANTIC_THEN_GESTURE -> "Auto"
                                ScrollExecutionStrategy.GESTURE_ONLY -> "Gesture"
                                ScrollExecutionStrategy.SEMANTIC_ONLY -> "Semantic"
                            }
                            DiagnosticChip(
                                label = label,
                                selected = params.strategy == strategy,
                                onClick = { onSelectScrollStrategy(strategy) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    Text(
                        text = "Swipe distance: ${(params.distanceFraction * 100).roundToInt()}% of display",
                        style = UecMonoLabelStyle,
                        color = palette.inkSecondary,
                    )
                    Slider(
                        value = params.distanceFraction,
                        onValueChange = onChangeSwipeDistance,
                        valueRange = SwipeConfig.MIN_DISTANCE_FRACTION..SwipeConfig.MAX_DISTANCE_FRACTION,
                    )

                    Text(
                        text = "Swipe duration: ${params.durationMs} ms",
                        style = UecMonoLabelStyle,
                        color = palette.inkSecondary,
                    )
                    Slider(
                        value = params.durationMs.toFloat(),
                        onValueChange = { onChangeSwipeDuration(it.roundToInt().toLong()) },
                        valueRange = 80f..800f,
                    )
                }

                HairlineDivider()

                SettingsToggleRow(
                    title = "3s Cross-App Delay",
                    subtitle = "Counts down 3 seconds before dispatch so you can switch to another app",
                    checked = params.useSwitchDelay,
                    onCheckedChange = onToggleSwitchDelay,
                )

                params.countdownSec?.let { sec ->
                    HairlineDivider()
                    Text(
                        text = "Dispatching in ${sec}s — switch to target app now",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.statusWarn,
                        modifier = Modifier.padding(horizontal = UecSpacing.md, vertical = UecSpacing.xs),
                    )
                }

                HairlineDivider()

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(UecSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(UecSpacing.xs),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(UecSpacing.xs),
                    ) {
                        Button(
                            onClick = { onTestScroll(Direction.UP) },
                            enabled = params.countdownSec == null,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Scroll Up")
                        }
                        Button(
                            onClick = { onTestScroll(Direction.DOWN) },
                            enabled = params.countdownSec == null,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Scroll Down")
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(UecSpacing.xs),
                    ) {
                        OutlinedButton(
                            onClick = { onTestSwipe(Direction.LEFT) },
                            enabled = params.countdownSec == null,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Swipe Left")
                        }
                        OutlinedButton(
                            onClick = { onTestSwipe(Direction.RIGHT) },
                            enabled = params.countdownSec == null,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Swipe Right")
                        }
                    }

                    Text(
                        text = "Last execution: ${a11y.lastResultLabel}",
                        style = UecMonoLabelStyle,
                        color = palette.inkSecondary,
                    )

                    Spacer(modifier = Modifier.height(UecSpacing.xxs))
                    Text(
                        text = "LOCAL SCROLL TARGET",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkTertiary,
                    )
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp),
                        shape = MaterialTheme.shapes.small,
                        color = palette.surfaceSubtle,
                        border = BorderStroke(1.dp, palette.hairline),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(vertical = UecSpacing.xs),
                        ) {
                            localScrollSamples.forEach { rowText ->
                                Text(
                                    text = rowText,
                                    style = UecMonoLabelStyle,
                                    color = palette.inkSecondary,
                                    modifier = Modifier.padding(horizontal = UecSpacing.sm, vertical = 6.dp),
                                )
                                HairlineDivider()
                            }
                        }
                    }
                }
            }
        }

        // 8. Diagnostic Logs Header & Filter Strip
        item {
            EditorialSectionHeader(
                title = "Diagnostic Logs (${filteredEvents.size})",
                trailing = {
                    TextButton(onClick = onClearLogs) {
                        Text(
                            text = "Clear log",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.inkSecondary,
                        )
                    }
                },
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(UecSpacing.xs),
            ) {
                DiagnosticLogFilter.entries.forEach { filter ->
                    DiagnosticChip(
                        label = filter.label,
                        selected = selectedFilter == filter,
                        onClick = { selectedFilter = filter },
                    )
                }
            }
        }

        if (filteredEvents.isEmpty()) {
            item {
                EmptyStatePanel(
                    title = "No matching events",
                    description = "Run a synthetic test, press phone volume keys while the app stays open, or tap your earbuds once the listener is running.",
                )
            }
        } else {
            items(
                items = filteredEvents,
                key = { event -> event.id },
            ) { event ->
                EditorialContainer {
                    DiagnosticEventRow(event = event, formatter = timeFormatter, zoneId = zoneId)
                }
            }
        }

        item {
            Spacer(modifier = Modifier.height(UecSpacing.md))
        }
    }
}

private fun formatMetricStats(stats: LatencyMetricStats): String =
    "avg ${LatencyMetricsRepository.formatMsValue(stats.avgMs)} • " +
        "p50 ${LatencyMetricsRepository.formatMsValue(stats.p50Ms)} • " +
        "p90 ${LatencyMetricsRepository.formatMsValue(stats.p90Ms)} • " +
        "p95 ${LatencyMetricsRepository.formatMsValue(stats.p95Ms)} • " +
        "p99 ${LatencyMetricsRepository.formatMsValue(stats.p99Ms)} • " +
        "max ${LatencyMetricsRepository.formatMsValue(stats.maxMs)}"

@Composable
private fun DiagnosticChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = UecPalette.current
    Surface(
        modifier = modifier
            .height(34.dp)
            .clickable(onClick = onClick),
        shape = MaterialTheme.shapes.small,
        color = if (selected) palette.accentSoft else palette.surfaceElevated,
        border = BorderStroke(1.dp, if (selected) palette.accent.copy(alpha = 0.55f) else palette.hairline),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) palette.onAccentSoft else palette.inkSecondary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun DiagnosticEventRow(
    event: DiagnosticEvent,
    formatter: DateTimeFormatter,
    zoneId: ZoneId,
) {
    val palette = UecPalette.current
    val timeLabel = remember(event.id, event.wallTimeMs) {
        formatter.format(Instant.ofEpochMilli(event.wallTimeMs).atZone(zoneId))
    }
    val deltaLabel = event.deltaFromPreviousMs?.let { "+${it}ms" } ?: "+0ms"
    val sourceColor = when {
        event.isSynthetic -> palette.statusWarn
        event.summary.contains("FAILED", ignoreCase = true) ||
            event.summary.contains("Unavailable", ignoreCase = true) -> palette.statusError
        event.source.isCapturedInput -> palette.statusOk
        else -> palette.inkPrimary
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = UecSpacing.md, vertical = UecSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (event.isSynthetic) "${event.source.label} • SYNTHETIC" else event.source.label,
                style = MaterialTheme.typography.labelSmall,
                color = sourceColor,
            )
            Text(
                text = "$timeLabel ($deltaLabel)",
                style = UecMonoLabelStyle,
                color = palette.inkTertiary,
            )
        }
        Text(
            text = event.summary,
            style = UecMonoBodyStyle,
            color = palette.inkPrimary,
        )
        if (event.details.isNotBlank()) {
            Text(
                text = event.details,
                style = UecMonoLabelStyle,
                color = palette.inkSecondary,
            )
        }
        event.keyMetadata?.let { key ->
            Text(
                text = "keyCode=${key.keyCode} (${key.keyCodeLabel}) action=${key.actionLabel} repeat=${key.repeatCount} scan=${key.scanCode} devId=${key.deviceId}",
                style = UecMonoLabelStyle,
                color = palette.inkTertiary,
            )
        }
    }
}
