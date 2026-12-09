package io.github.ekansh116.uec.ui

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.github.ekansh116.uec.input.BluetoothPermissions

class MainActivity : ComponentActivity() {

    private val viewModel: DiagnosticViewModel by viewModels()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshPermissions()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val initialState = viewModel.uiState.value
        setContent {
            val state by produceState(
                initialValue = initialState,
                key1 = viewModel.uiState,
                key2 = this@MainActivity,
            ) {
                this@MainActivity.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    viewModel.uiState.collect { value = it }
                }
            }
            val profileCallbacks = remember(viewModel) {
                ProfileCallbacks(
                    onSelectProfile = viewModel::selectProfile,
                    onCreateProfile = viewModel::createProfile,
                    onUpdateProfile = viewModel::updateProfile,
                    onDuplicateProfile = viewModel::duplicateProfile,
                    onDeleteProfile = viewModel::deleteProfile,
                    onSetProfileMappingEnabled = viewModel::setProfileMappingEnabled,
                    onSetProfileTriggerMapping = viewModel::setProfileTriggerMapping,
                    onResetProfileMappings = viewModel::resetProfileMappings,
                    onResetProfileCapabilities = viewModel::resetProfileCapabilities,
                )
            }
            UecTheme(preference = state.themePreference) {
                UecApp(
                    state = state,
                    profileCallbacks = profileCallbacks,
                    onRequestPermissions = ::requestRequiredPermissions,
                    onSetUecActive = viewModel::setUecActive,
                    onSelectThemePreference = viewModel::setThemePreference,
                    onStartProbe = viewModel::startMediaProbe,
                    onStopProbe = viewModel::stopMediaProbe,
                    onSelectCompatibilityMode = viewModel::setCompatibilityMode,
                    onSetMappingEnabled = viewModel::setMappingEnabled,
                    onSetTriggerMapping = viewModel::setTriggerMapping,
                    onResetDefaultMappings = viewModel::resetDefaultMappings,
                    onToggleForegroundKeyCapture = viewModel::setForegroundKeyCaptureEnabled,
                    onSendSyntheticTest = viewModel::sendSyntheticTestEvent,
                    onClearLogs = viewModel::clearLogs,
                    onCopyReport = viewModel::copyReportToClipboard,
                    onInspectGatt = viewModel::inspectGatt,
                    onDisconnectGatt = viewModel::disconnectGatt,
                    onReadCharacteristic = viewModel::readGattCharacteristic,
                    onToggleGattNotify = viewModel::toggleGattNotification,
                    onOpenAccessibilitySettings = viewModel::openAccessibilitySettings,
                    onSelectScrollStrategy = viewModel::setScrollStrategy,
                    onChangeSwipeDistance = viewModel::setSwipeDistanceFraction,
                    onChangeSwipeDuration = viewModel::setSwipeDurationMs,
                    onToggleSwitchDelay = viewModel::setUseSwitchDelay,
                    onTestScroll = viewModel::triggerTestScroll,
                    onTestSwipe = viewModel::triggerTestSwipe,
                    onBannerShown = viewModel::dismissBanner,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshPermissions()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        viewModel.onActivityKeyEvent(event)
        return super.dispatchKeyEvent(event)
    }

    private fun requestRequiredPermissions() {
        val missing = BluetoothPermissions.requiredRuntimePermissions()
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        } else {
            viewModel.refreshPermissions()
        }
    }
}
