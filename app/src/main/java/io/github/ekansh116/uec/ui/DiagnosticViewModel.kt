package io.github.ekansh116.uec.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.KeyEvent
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.ekansh116.uec.accessibility.AccessibilityServiceStatusChecker
import io.github.ekansh116.uec.action.AccessibilityActionExecutor
import io.github.ekansh116.uec.action.AccessibilityEngineState
import io.github.ekansh116.uec.action.Direction
import io.github.ekansh116.uec.action.ScrollExecutionStrategy
import io.github.ekansh116.uec.action.SwipeConfig
import io.github.ekansh116.uec.action.UecAction
import io.github.ekansh116.uec.diagnostics.CaptureEventStats
import io.github.ekansh116.uec.diagnostics.DeviceEnvironmentInfo
import io.github.ekansh116.uec.diagnostics.DiagnosticEvent
import io.github.ekansh116.uec.diagnostics.DiagnosticExecutors
import io.github.ekansh116.uec.diagnostics.EventLogRepository
import io.github.ekansh116.uec.diagnostics.EventSource
import io.github.ekansh116.uec.diagnostics.LatencyMetricsRepository
import io.github.ekansh116.uec.diagnostics.LatencySnapshot
import io.github.ekansh116.uec.input.AudioCompatibilityMode
import io.github.ekansh116.uec.input.BleGattDiscoveryManager
import io.github.ekansh116.uec.input.BluetoothAudioMonitor
import io.github.ekansh116.uec.input.BluetoothEnvironmentSnapshot
import io.github.ekansh116.uec.input.BluetoothPermissions
import io.github.ekansh116.uec.input.BondedBluetoothDeviceInfo
import io.github.ekansh116.uec.input.DiagnosticMediaService
import io.github.ekansh116.uec.input.GattDiscoveryState
import io.github.ekansh116.uec.input.KeyEventFormatter
import io.github.ekansh116.uec.input.MediaProbeStatus
import io.github.ekansh116.uec.mapping.MappedActionType
import io.github.ekansh116.uec.mapping.MappingConfiguration
import io.github.ekansh116.uec.mapping.NormalizedTrigger
import io.github.ekansh116.uec.profile.DeviceCapabilities
import io.github.ekansh116.uec.profile.DeviceIdentity
import io.github.ekansh116.uec.profile.DeviceIdentityReference
import io.github.ekansh116.uec.profile.DeviceProfile
import io.github.ekansh116.uec.profile.DeviceProfileRepository
import io.github.ekansh116.uec.profile.DeviceProfileRepositoryState
import io.github.ekansh116.uec.profile.ProfileSelectionReason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class ActionTestParameters(
    val strategy: ScrollExecutionStrategy = ScrollExecutionStrategy.SEMANTIC_THEN_GESTURE,
    val distanceFraction: Float = SwipeConfig.DEFAULT_DISTANCE_FRACTION,
    val durationMs: Long = SwipeConfig.DEFAULT_DURATION_MS,
    val useSwitchDelay: Boolean = false,
    val countdownSec: Int? = null,
)

@Immutable
data class ControlsUiState(
    val themePreference: ThemePreference = ThemePreference.SYSTEM,
    val hasNotificationsPermission: Boolean = true,
    val bluetooth: BluetoothEnvironmentSnapshot = BluetoothEnvironmentSnapshot(),
    val mediaProbe: MediaProbeStatus = MediaProbeStatus(),
    val compatibilityMode: AudioCompatibilityMode = AudioCompatibilityMode.COMBINED,
    val accessibility: AccessibilityEngineState = AccessibilityEngineState(),
    val mappingConfig: MappingConfiguration = MappingConfiguration(),
    val activeProfile: DeviceProfile = DeviceProfile.createDefaultFallback(createdAtMs = 0L),
    val activeCapabilities: DeviceCapabilities = DeviceCapabilities.empty(),
    val selectionReason: ProfileSelectionReason = ProfileSelectionReason.DEFAULT_FALLBACK,
    val availableProfiles: List<DeviceProfile> = emptyList(),
    val unmatchedConnectedDevice: DeviceIdentity? = null,
)

@Immutable
data class DevicesUiState(
    val bluetooth: BluetoothEnvironmentSnapshot = BluetoothEnvironmentSnapshot(),
    val gatt: GattDiscoveryState = GattDiscoveryState(),
    val profiles: List<DeviceProfile> = emptyList(),
    val capabilitiesByProfileId: Map<String, DeviceCapabilities> = emptyMap(),
    val activeProfile: DeviceProfile = DeviceProfile.createDefaultFallback(createdAtMs = 0L),
    val selectionReason: ProfileSelectionReason = ProfileSelectionReason.DEFAULT_FALLBACK,
    val unmatchedConnectedDevice: DeviceIdentity? = null,
)

@Immutable
data class DiagnosticUiState(
    val env: DeviceEnvironmentInfo = DeviceEnvironmentInfo.current(),
    val themePreference: ThemePreference = ThemePreference.SYSTEM,
    val hasNotificationsPermission: Boolean = true,
    val bluetooth: BluetoothEnvironmentSnapshot = BluetoothEnvironmentSnapshot(),
    val mediaProbe: MediaProbeStatus = MediaProbeStatus(),
    val compatibilityMode: AudioCompatibilityMode = AudioCompatibilityMode.COMBINED,
    val foregroundKeyCaptureEnabled: Boolean = true,
    val gatt: GattDiscoveryState = GattDiscoveryState(),
    val accessibility: AccessibilityEngineState = AccessibilityEngineState(),
    val mappingConfig: MappingConfiguration = MappingConfiguration(),
    val profiles: List<DeviceProfile> = emptyList(),
    val capabilitiesByProfileId: Map<String, DeviceCapabilities> = emptyMap(),
    val activeProfile: DeviceProfile = DeviceProfile.createDefaultFallback(createdAtMs = 0L),
    val activeCapabilities: DeviceCapabilities = DeviceCapabilities.empty(),
    val selectionReason: ProfileSelectionReason = ProfileSelectionReason.DEFAULT_FALLBACK,
    val unmatchedConnectedDevice: DeviceIdentity? = null,
    val actionTest: ActionTestParameters = ActionTestParameters(),
    val events: List<DiagnosticEvent> = emptyList(),
    val captureStats: CaptureEventStats = CaptureEventStats(),
    val latency: LatencySnapshot = LatencySnapshot(),
    val statusBanner: String? = null,
) {
    fun toControlsUiState(): ControlsUiState = ControlsUiState(
        themePreference = themePreference,
        hasNotificationsPermission = hasNotificationsPermission,
        bluetooth = bluetooth,
        mediaProbe = mediaProbe,
        compatibilityMode = compatibilityMode,
        accessibility = accessibility,
        mappingConfig = mappingConfig,
        activeProfile = activeProfile,
        activeCapabilities = activeCapabilities,
        selectionReason = selectionReason,
        availableProfiles = profiles,
        unmatchedConnectedDevice = unmatchedConnectedDevice,
    )

    fun toDevicesUiState(): DevicesUiState = DevicesUiState(
        bluetooth = bluetooth,
        gatt = gatt,
        profiles = profiles,
        capabilitiesByProfileId = capabilitiesByProfileId,
        activeProfile = activeProfile,
        selectionReason = selectionReason,
        unmatchedConnectedDevice = unmatchedConnectedDevice,
    )
}

class DiagnosticViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val logRepository = EventLogRepository.shared
    private val latencyRepository = LatencyMetricsRepository.shared
    private val actionExecutor = AccessibilityActionExecutor.shared
    private val profileRepository = DeviceProfileRepository.getInstance(appContext)
    private val themeStorage = SharedPrefsThemePreferenceStorage(appContext)
    private val bluetoothMonitor = BluetoothAudioMonitor.acquireShared(appContext)
    private val gattManager = BleGattDiscoveryManager(appContext, logRepository)

    private val _themePreference = MutableStateFlow(themeStorage.load())
    private val _compatibilityMode = MutableStateFlow(AudioCompatibilityMode.COMBINED)
    private val _foregroundKeyCaptureEnabled = MutableStateFlow(true)
    private val _hasNotificationsPermission = MutableStateFlow(BluetoothPermissions.hasPostNotifications(appContext))
    private val _actionTest = MutableStateFlow(ActionTestParameters())
    private val _statusBanner = MutableStateFlow<String?>(null)

    private data class LocalControls(
        val themePreference: ThemePreference,
        val compatibilityMode: AudioCompatibilityMode,
        val foregroundKeyCaptureEnabled: Boolean,
        val hasNotificationsPermission: Boolean,
        val profileState: DeviceProfileRepositoryState,
        val actionTest: ActionTestParameters,
        val statusBanner: String?,
    )

    private val localControls = combine(
        _themePreference,
        _compatibilityMode,
        _foregroundKeyCaptureEnabled,
        _hasNotificationsPermission,
        profileRepository.state,
        _actionTest,
        _statusBanner,
    ) { args ->
        LocalControls(
            themePreference = args[0] as ThemePreference,
            compatibilityMode = args[1] as AudioCompatibilityMode,
            foregroundKeyCaptureEnabled = args[2] as Boolean,
            hasNotificationsPermission = args[3] as Boolean,
            profileState = args[4] as DeviceProfileRepositoryState,
            actionTest = args[5] as ActionTestParameters,
            statusBanner = args[6] as String?,
        )
    }

    private data class TelemetrySnapshot(
        val events: List<DiagnosticEvent>,
        val stats: CaptureEventStats,
        val latency: LatencySnapshot,
    )

    private val telemetrySnapshot = combine(
        logRepository.events,
        logRepository.captureStats,
        latencyRepository.snapshot,
    ) { events, stats, latency ->
        TelemetrySnapshot(events, stats, latency)
    }.coalesceEvery(UI_TELEMETRY_THROTTLE_MS)

    private val serviceSnapshots = combine(
        bluetoothMonitor.snapshot,
        DiagnosticMediaService.status,
        gattManager.state,
        actionExecutor.state,
    ) { bt, probe, gatt, a11y ->
        ServiceSnapshots(bt, probe, gatt, a11y)
    }

    private data class ServiceSnapshots(
        val bt: BluetoothEnvironmentSnapshot,
        val probe: MediaProbeStatus,
        val gatt: GattDiscoveryState,
        val a11y: AccessibilityEngineState,
    )

    val uiState: StateFlow<DiagnosticUiState> = combine(
        serviceSnapshots,
        telemetrySnapshot,
        localControls,
    ) { services, telemetry, local ->
        val ps = local.profileState
        DiagnosticUiState(
            env = DeviceEnvironmentInfo.current(),
            themePreference = local.themePreference,
            hasNotificationsPermission = local.hasNotificationsPermission,
            bluetooth = services.bt,
            mediaProbe = services.probe,
            compatibilityMode = local.compatibilityMode,
            foregroundKeyCaptureEnabled = local.foregroundKeyCaptureEnabled,
            gatt = services.gatt,
            accessibility = services.a11y,
            mappingConfig = ps.activeProfile.mappingConfig,
            profiles = ps.profiles,
            capabilitiesByProfileId = ps.capabilitiesByProfileId,
            activeProfile = ps.activeProfile,
            activeCapabilities = ps.activeCapabilities,
            selectionReason = ps.selectionReason,
            unmatchedConnectedDevice = ps.unmatchedConnectedDevice,
            actionTest = local.actionTest,
            events = telemetry.events,
            captureStats = telemetry.stats,
            latency = telemetry.latency,
            statusBanner = local.statusBanner,
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = DiagnosticUiState(),
        )

    init {
        refreshAccessibilityStatusAsync()
    }

    override fun onCleared() {
        BluetoothAudioMonitor.releaseShared()
        gattManager.disconnect()
        super.onCleared()
    }

    fun refreshPermissions() {
        _hasNotificationsPermission.value = BluetoothPermissions.hasPostNotifications(appContext)
        bluetoothMonitor.refresh()
        refreshAccessibilityStatusAsync()
    }

    fun refreshAccessibilityStatus() {
        refreshAccessibilityStatusAsync()
    }

    private fun refreshAccessibilityStatusAsync() {
        viewModelScope.launch(Dispatchers.Default) {
            val enabled = AccessibilityServiceStatusChecker.isServiceEnabledInSettings(appContext)
            actionExecutor.updateSettingsEnabled(enabled)
        }
    }

    fun setThemePreference(preference: ThemePreference) {
        themeStorage.save(preference)
        _themePreference.value = preference
    }

    fun setUecActive(active: Boolean) {
        if (active) {
            if (!profileRepository.currentActiveMappingSnapshot().configuration.isEnabled) {
                profileRepository.setActiveMappingEnabled(true)
            }
            DiagnosticMediaService.start(appContext, _compatibilityMode.value)
            _statusBanner.value = if (actionExecutor.state.value.isServiceConnected) {
                "UEC enabled (${_compatibilityMode.value.label})"
            } else {
                "Listener started — enable Accessibility Service to perform actions"
            }
        } else {
            DiagnosticMediaService.stop(appContext)
            _statusBanner.value = "UEC paused — audio routing released"
        }
    }

    fun startMediaProbe() {
        DiagnosticMediaService.start(appContext, _compatibilityMode.value)
    }

    fun stopMediaProbe() {
        DiagnosticMediaService.stop(appContext)
    }

    fun setCompatibilityMode(mode: AudioCompatibilityMode) {
        _compatibilityMode.value = mode
        if (DiagnosticMediaService.status.value.serviceRunning) {
            DiagnosticMediaService.setCompatibilityMode(appContext, mode)
        }
        _statusBanner.value = "Audio mode: ${mode.label}"
    }

    fun setMappingEnabled(enabled: Boolean) {
        profileRepository.setActiveMappingEnabled(enabled)
        DiagnosticExecutors.background.invoke {
            val activeName = profileRepository.currentActiveMappingSnapshot().profileName ?: "Active"
            logRepository.record(
                source = EventSource.MAPPING_ENGINE,
                summary = "Earbud mapping ${if (enabled) "enabled" else "disabled"} ($activeName)",
            )
        }
        _statusBanner.value = if (enabled) "Action execution enabled" else "Action execution paused"
    }

    fun setTriggerMapping(trigger: NormalizedTrigger, action: MappedActionType) {
        profileRepository.setActiveMapping(trigger, action)
        DiagnosticExecutors.background.invoke {
            val activeName = profileRepository.currentActiveMappingSnapshot().profileName ?: "Active"
            logRepository.record(
                source = EventSource.MAPPING_ENGINE,
                summary = "Updated mapping ($activeName): ${trigger.name} -> ${action.label}",
            )
        }
        _statusBanner.value = "${triggerEditorialName(trigger)} → ${action.label}"
    }

    fun resetDefaultMappings() {
        profileRepository.resetActiveMappings()
        DiagnosticExecutors.background.invoke {
            val activeName = profileRepository.currentActiveMappingSnapshot().profileName ?: "Active"
            logRepository.record(
                source = EventSource.MAPPING_ENGINE,
                summary = "Mappings reset to defaults ($activeName)",
            )
        }
        _statusBanner.value = "Mappings reset to defaults"
    }

    fun selectProfile(profileId: String) {
        if (profileRepository.selectProfile(profileId)) {
            val selected = profileRepository.currentState().activeProfile
            DiagnosticExecutors.background.invoke {
                logRepository.record(
                    source = EventSource.MAPPING_ENGINE,
                    summary = "Active profile selected: ${selected.displayName}",
                    details = "profileId=${selected.id}",
                )
            }
            _statusBanner.value = "Active profile: ${selected.displayName}"
        }
    }

    fun createProfile(
        displayName: String,
        deviceIdentity: DeviceIdentityReference?,
        copyFromProfileId: String?,
        notes: String,
        autoActivateOnConnect: Boolean,
        activateImmediately: Boolean,
    ) {
        val created = profileRepository.createProfile(
            displayName = displayName,
            deviceIdentity = deviceIdentity,
            copyMappingsFromProfileId = copyFromProfileId,
            notes = notes,
            autoActivateOnConnect = autoActivateOnConnect,
            activateImmediately = activateImmediately,
        )
        DiagnosticExecutors.background.invoke {
            logRepository.record(
                source = EventSource.MAPPING_ENGINE,
                summary = "Created profile: ${created.displayName}",
                details = "id=${created.id}, active=$activateImmediately",
            )
        }
        _statusBanner.value = if (activateImmediately) {
            "Created & activated '${created.displayName}'"
        } else {
            "Created profile '${created.displayName}'"
        }
    }

    fun updateProfile(
        profileId: String,
        displayName: String,
        notes: String,
        autoActivateOnConnect: Boolean,
        deviceIdentity: DeviceIdentityReference?,
    ) {
        val updated = profileRepository.updateProfile(
            profileId = profileId,
            displayName = displayName,
            notes = notes,
            autoActivateOnConnect = autoActivateOnConnect,
            deviceIdentity = deviceIdentity,
        ) ?: return
        DiagnosticExecutors.background.invoke {
            logRepository.record(
                source = EventSource.MAPPING_ENGINE,
                summary = "Updated profile: ${updated.displayName}",
                details = "id=${updated.id}",
            )
        }
        _statusBanner.value = "Saved '${updated.displayName}'"
    }

    fun duplicateProfile(
        profileId: String,
        newDisplayName: String? = null,
        preserveDeviceBinding: Boolean = false,
        activateImmediately: Boolean = false,
    ) {
        val duplicated = profileRepository.duplicateProfile(
            sourceProfileId = profileId,
            newDisplayName = newDisplayName,
            preserveDeviceBinding = preserveDeviceBinding,
            activateImmediately = activateImmediately,
        ) ?: return
        DiagnosticExecutors.background.invoke {
            logRepository.record(
                source = EventSource.MAPPING_ENGINE,
                summary = "Duplicated profile: ${duplicated.displayName}",
                details = "id=${duplicated.id}",
            )
        }
        _statusBanner.value = "Duplicated as '${duplicated.displayName}'"
    }

    fun deleteProfile(profileId: String) {
        val targetName = profileRepository.currentState().profiles.firstOrNull { it.id == profileId }?.displayName
        if (profileRepository.deleteProfile(profileId)) {
            DiagnosticExecutors.background.invoke {
                logRepository.record(
                    source = EventSource.MAPPING_ENGINE,
                    summary = "Deleted profile: ${targetName ?: profileId}",
                )
            }
            _statusBanner.value = "Deleted '${targetName ?: "profile"}'"
        }
    }

    fun setProfileMappingEnabled(profileId: String, enabled: Boolean) {
        profileRepository.setProfileMappingEnabled(profileId, enabled)
    }

    fun setProfileTriggerMapping(
        profileId: String,
        trigger: NormalizedTrigger,
        action: MappedActionType,
    ) {
        if (profileRepository.setProfileMapping(profileId, trigger, action)) {
            _statusBanner.value = "${triggerEditorialName(trigger)} → ${action.label}"
        }
    }

    fun resetProfileMappings(profileId: String) {
        if (profileRepository.resetProfileMappings(profileId)) {
            _statusBanner.value = "Profile mappings reset to defaults"
        }
    }

    fun resetProfileCapabilities(profileId: String) {
        if (profileRepository.resetProfileCapabilities(profileId)) {
            _statusBanner.value = "Observed capabilities cleared"
        }
    }

    fun setForegroundKeyCaptureEnabled(enabled: Boolean) {
        _foregroundKeyCaptureEnabled.value = enabled
        DiagnosticExecutors.background.invoke {
            logRepository.record(
                source = EventSource.SYSTEM_INFO,
                summary = "Foreground Activity key capture ${if (enabled) "enabled" else "disabled"}",
            )
        }
    }

    fun onActivityKeyEvent(event: KeyEvent) {
        if (!_foregroundKeyCaptureEnabled.value) return
        DiagnosticExecutors.background.invoke {
            val meta = KeyEventFormatter.toMetadata(event)
            logRepository.record(
                source = EventSource.ACTIVITY_KEY_EVENT,
                summary = KeyEventFormatter.formatSummary(meta),
                details = "window=MainActivity, ${KeyEventFormatter.formatDetails(meta)}",
                keyMetadata = meta,
            )
        }
    }

    fun sendSyntheticTestEvent() {
        DiagnosticExecutors.background.invoke {
            val syntheticKeyEvent = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            val meta = KeyEventFormatter.toMetadata(syntheticKeyEvent)
            logRepository.record(
                source = EventSource.SYNTHETIC_TEST,
                summary = "[SYNTHETIC] ${KeyEventFormatter.formatSummary(meta)}",
                details = "NOT HARDWARE — exercises KeyEventFormatter -> EventLogRepository -> Compose UI; ${KeyEventFormatter.formatDetails(meta)}",
                keyMetadata = meta,
                isSynthetic = true,
            )
        }
        _statusBanner.value = "Synthetic test event recorded (not hardware)"
    }

    fun setScrollStrategy(strategy: ScrollExecutionStrategy) {
        _actionTest.value = _actionTest.value.copy(strategy = strategy)
    }

    fun setSwipeDistanceFraction(fraction: Float) {
        _actionTest.value = _actionTest.value.copy(
            distanceFraction = fraction.coerceIn(
                SwipeConfig.MIN_DISTANCE_FRACTION,
                SwipeConfig.MAX_DISTANCE_FRACTION,
            )
        )
    }

    fun setSwipeDurationMs(durationMs: Long) {
        _actionTest.value = _actionTest.value.copy(durationMs = durationMs.coerceIn(80L, 1_000L))
    }

    fun setUseSwitchDelay(enabled: Boolean) {
        _actionTest.value = _actionTest.value.copy(useSwitchDelay = enabled)
    }

    fun triggerTestScroll(direction: Direction) {
        val params = _actionTest.value
        val config = SwipeConfig(
            distanceFraction = params.distanceFraction,
            durationMs = params.durationMs,
        )
        executeActionWithOptionalDelay(
            UecAction.Scroll(
                direction = direction,
                strategy = params.strategy,
                swipeFallback = config,
            )
        )
    }

    fun triggerTestSwipe(fingerDirection: Direction) {
        val params = _actionTest.value
        val config = SwipeConfig(
            distanceFraction = params.distanceFraction,
            durationMs = params.durationMs,
        )
        executeActionWithOptionalDelay(
            UecAction.Swipe(
                fingerDirection = fingerDirection,
                config = config,
            )
        )
    }

    private fun executeActionWithOptionalDelay(action: UecAction) {
        val params = _actionTest.value
        if (!params.useSwitchDelay) {
            actionExecutor.execute(action, diagnosticDispatcher = DiagnosticExecutors.background)
            return
        }
        if (params.countdownSec != null) return

        viewModelScope.launch {
            for (sec in 3 downTo 1) {
                _actionTest.value = _actionTest.value.copy(countdownSec = sec)
                delay(1_000L)
            }
            _actionTest.value = _actionTest.value.copy(countdownSec = null)
            actionExecutor.execute(action, diagnosticDispatcher = DiagnosticExecutors.background)
        }
    }

    fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
    }

    fun clearLogs() {
        DiagnosticExecutors.background.invoke {
            logRepository.clear()
            latencyRepository.clear()
        }
        _statusBanner.value = "Diagnostic log cleared"
    }

    fun copyReportToClipboard() {
        val state = uiState.value
        viewModelScope.launch(Dispatchers.Default) {
            val liveProbe = DiagnosticMediaService.status.value
            val liveA11y = actionExecutor.state.value
            val sessionSummary = buildString {
                append("serviceRunning=${liveProbe.serviceRunning}, ")
                append("sessionCreated=${liveProbe.sessionCreated}, ")
                append("sessionActive=${liveProbe.sessionActive}, ")
                append("callbackRegistered=${liveProbe.callbackRegistered}, ")
                append("captureRunning=${liveProbe.captureRunning}, ")
                append("compatMode=${liveProbe.compatibilityMode.name}, ")
                append("hasAudioFocus=${liveProbe.hasAudioFocus}, ")
                append("silentTrackActive=${liveProbe.silentTrackActive}, ")
                append("systemPlayback=${liveProbe.systemPlaybackDetected}, ")
                append("state=${liveProbe.playbackStateLabel}")
                liveProbe.lastError?.let { append(", lastError=$it") }
            }
            val fgSummary = buildString {
                append(if (state.foregroundKeyCaptureEnabled) "Enabled (MainActivity.dispatchKeyEvent)" else "Disabled")
                append(" | A11y(enabled=${liveA11y.isServiceEnabledInSettings}, connected=${liveA11y.isServiceConnected}, fg=${liveA11y.foregroundPackage ?: "none"})")
            }
            val activeProfileSummary = buildString {
                append("${state.activeProfile.displayName} (id=${state.activeProfile.id}, ")
                append("reason=${state.selectionReason.label}, ")
                append("identity=${state.activeProfile.deviceIdentity?.displaySummary() ?: "none/fallback"})")
            }
            val report = logRepository.buildDiagnosticReport(
                env = state.env,
                connectedAudioSummary = state.bluetooth.conciseAudioSummary(),
                sessionStatusSummary = sessionSummary,
                foregroundCaptureSummary = fgSummary,
                latencySummaryText = latencyRepository.formatReportSummary(),
                activeProfileSummary = activeProfileSummary,
            )

            withContext(Dispatchers.Main) {
                val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("UEC Diagnostic Report", report))
                _statusBanner.value = "Diagnostic report copied to clipboard"
            }
        }
    }

    fun inspectGatt(device: BondedBluetoothDeviceInfo) {
        gattManager.inspectDevice(device)
    }

    fun disconnectGatt() {
        gattManager.disconnect()
    }

    fun readGattCharacteristic(serviceUuid: String, characteristicUuid: String) {
        gattManager.readCharacteristic(serviceUuid, characteristicUuid)
    }

    fun toggleGattNotification(serviceUuid: String, characteristicUuid: String, enable: Boolean) {
        gattManager.toggleNotification(serviceUuid, characteristicUuid, enable)
    }

    fun dismissBanner() {
        _statusBanner.value = null
    }

    private fun <T> Flow<T>.coalesceEvery(windowMs: Long): Flow<T> = flow {
        conflate().collect { value ->
            emit(value)
            delay(windowMs)
        }
    }

    companion object {
        private const val UI_TELEMETRY_THROTTLE_MS = 100L
    }
}
