package io.github.ekansh116.uec.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.ekansh116.uec.action.Direction
import io.github.ekansh116.uec.action.ScrollExecutionStrategy
import io.github.ekansh116.uec.input.AudioCompatibilityMode
import io.github.ekansh116.uec.input.BondedBluetoothDeviceInfo
import io.github.ekansh116.uec.mapping.MappedActionType
import io.github.ekansh116.uec.mapping.NormalizedTrigger

enum class UecDestination(val label: String) {
    CONTROLS("Controls"),
    DEVICES("Devices"),
    DIAGNOSTICS("Diagnostics"),
}

@Composable
fun UecApp(
    state: DiagnosticUiState,
    profileCallbacks: ProfileCallbacks,
    onRequestPermissions: () -> Unit,
    onSetUecActive: (Boolean) -> Unit,
    onSelectThemePreference: (ThemePreference) -> Unit,
    onStartProbe: () -> Unit,
    onStopProbe: () -> Unit,
    onSelectCompatibilityMode: (AudioCompatibilityMode) -> Unit,
    onSetMappingEnabled: (Boolean) -> Unit,
    onSetTriggerMapping: (NormalizedTrigger, MappedActionType) -> Unit,
    onResetDefaultMappings: () -> Unit,
    onToggleForegroundKeyCapture: (Boolean) -> Unit,
    onSendSyntheticTest: () -> Unit,
    onClearLogs: () -> Unit,
    onCopyReport: () -> Unit,
    onInspectGatt: (BondedBluetoothDeviceInfo) -> Unit,
    onDisconnectGatt: () -> Unit,
    onReadCharacteristic: (String, String) -> Unit,
    onToggleGattNotify: (String, String, Boolean) -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onSelectScrollStrategy: (ScrollExecutionStrategy) -> Unit,
    onChangeSwipeDistance: (Float) -> Unit,
    onChangeSwipeDuration: (Long) -> Unit,
    onToggleSwitchDelay: (Boolean) -> Unit,
    onTestScroll: (Direction) -> Unit,
    onTestSwipe: (Direction) -> Unit,
    onBannerShown: () -> Unit,
) {
    val palette = UecPalette.current
    var destination by rememberSaveable { mutableStateOf(UecDestination.CONTROLS) }
    var showThemeSheet by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    // Surface explicit feedback banners from ViewModel interactions.
    LaunchedEffect(state.statusBanner) {
        val msg = state.statusBanner
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            onBannerShown()
        }
    }

    // Surface unobtrusive feedback when Bluetooth audio routes connect/disconnect mid-session.
    val audioRouteKey = state.bluetooth.activeAudioRoutes.joinToString("|") { it.productName }
    var previousAudioKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(audioRouteKey) {
        val prior = previousAudioKey
        previousAudioKey = audioRouteKey
        if (prior != null && prior != audioRouteKey) {
            val feedback = if (audioRouteKey.isBlank()) {
                "Bluetooth audio disconnected"
            } else {
                "Connected: ${state.bluetooth.activeAudioRoutes.first().productName}"
            }
            snackbarHostState.showSnackbar(feedback)
        }
    }

    // Notify on mid-session accessibility transitions once initialized.
    var previousA11yConnected by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(state.accessibility.isServiceConnected) {
        val prior = previousA11yConnected
        previousA11yConnected = state.accessibility.isServiceConnected
        if (prior != null && prior != state.accessibility.isServiceConnected) {
            snackbarHostState.showSnackbar(
                if (state.accessibility.isServiceConnected) {
                    "Accessibility engine connected"
                } else {
                    "Accessibility service disconnected — gestures unavailable"
                }
            )
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.canvas),
    ) {
        val useNavigationRail = maxWidth >= 680.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = palette.canvas,
            contentColor = palette.inkPrimary,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                UecEditorialTopBar(
                    destination = destination,
                    themePreference = state.themePreference,
                    isDark = palette.isDark,
                    onClickTheme = { showThemeSheet = true },
                )
            },
            bottomBar = {
                if (!useNavigationRail) {
                    UecBottomBar(
                        selected = destination,
                        onSelect = { destination = it },
                    )
                }
            },
            snackbarHost = { SnackbarHost(snackbarHostState) },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            ) {
                if (useNavigationRail) {
                    UecSideRail(
                        selected = destination,
                        onSelect = { destination = it },
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    AnimatedContent(
                        targetState = destination,
                        transitionSpec = { fadeIn(tween(170)) togetherWith fadeOut(tween(120)) },
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = UecSpacing.maxContentWidth),
                        label = "destinationTransition",
                    ) { target ->
                        when (target) {
                            UecDestination.CONTROLS -> {
                                val controlsState = remember(
                                    state.themePreference,
                                    state.hasNotificationsPermission,
                                    state.bluetooth,
                                    state.mediaProbe,
                                    state.compatibilityMode,
                                    state.accessibility,
                                    state.mappingConfig,
                                    state.activeProfile,
                                    state.activeCapabilities,
                                    state.selectionReason,
                                    state.profiles,
                                    state.unmatchedConnectedDevice,
                                ) { state.toControlsUiState() }
                                ControlsScreen(
                                    state = controlsState,
                                    profileCallbacks = profileCallbacks,
                                    onSetUecActive = onSetUecActive,
                                    onSetMappingEnabled = onSetMappingEnabled,
                                    onSetTriggerMapping = onSetTriggerMapping,
                                    onResetDefaultMappings = onResetDefaultMappings,
                                    onSelectCompatibilityMode = onSelectCompatibilityMode,
                                    onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                                    onRequestPermissions = onRequestPermissions,
                                    onOpenDevicesTab = { destination = UecDestination.DEVICES },
                                    onOpenThemeSelector = { showThemeSheet = true },
                                )
                            }
                            UecDestination.DEVICES -> {
                                val devicesState = remember(
                                    state.bluetooth,
                                    state.gatt,
                                    state.profiles,
                                    state.capabilitiesByProfileId,
                                    state.activeProfile,
                                    state.selectionReason,
                                    state.unmatchedConnectedDevice,
                                ) {
                                    state.toDevicesUiState()
                                }
                                DevicesScreen(
                                    state = devicesState,
                                    profileCallbacks = profileCallbacks,
                                    onRequestPermissions = onRequestPermissions,
                                    onInspectGatt = onInspectGatt,
                                    onDisconnectGatt = onDisconnectGatt,
                                    onReadCharacteristic = onReadCharacteristic,
                                    onToggleGattNotify = onToggleGattNotify,
                                )
                            }
                            UecDestination.DIAGNOSTICS -> DiagnosticsScreen(
                                state = state,
                                onStartProbe = onStartProbe,
                                onStopProbe = onStopProbe,
                                onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                                onToggleForegroundKeyCapture = onToggleForegroundKeyCapture,
                                onSendSyntheticTest = onSendSyntheticTest,
                                onSelectScrollStrategy = onSelectScrollStrategy,
                                onChangeSwipeDistance = onChangeSwipeDistance,
                                onChangeSwipeDuration = onChangeSwipeDuration,
                                onToggleSwitchDelay = onToggleSwitchDelay,
                                onTestScroll = onTestScroll,
                                onTestSwipe = onTestSwipe,
                                onCopyReport = onCopyReport,
                                onClearLogs = onClearLogs,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showThemeSheet) {
        ThemeSelectorBottomSheet(
            currentPreference = state.themePreference,
            onSelectPreference = onSelectThemePreference,
            onDismiss = { showThemeSheet = false },
        )
    }
}

@Composable
private fun UecEditorialTopBar(
    destination: UecDestination,
    themePreference: ThemePreference,
    isDark: Boolean,
    onClickTheme: () -> Unit,
) {
    val palette = UecPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.canvas)
            .statusBarsPadding()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = UecSpacing.md, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                UecIcons.BrandMark(
                    primaryInk = palette.accent,
                    cutoutInk = palette.canvas,
                    size = 34.dp,
                )
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = "UNIVERSAL EARBUD CONTROLLER",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkTertiary,
                    )
                    Text(
                        text = destination.label,
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.inkPrimary,
                    )
                }
            }

            Surface(
                modifier = Modifier
                    .height(34.dp)
                    .clickable(onClick = onClickTheme),
                shape = MaterialTheme.shapes.small,
                color = palette.surfaceElevated,
                border = BorderStroke(1.dp, palette.hairline),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    UecIcons.ThemeGlyph(
                        color = palette.inkPrimary,
                        isDark = isDark,
                        size = 14.dp,
                    )
                    Text(
                        text = themePreference.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.inkPrimary,
                    )
                }
            }
        }
        HairlineDivider()
    }
}

@Composable
private fun UecBottomBar(
    selected: UecDestination,
    onSelect: (UecDestination) -> Unit,
) {
    val palette = UecPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.surfaceElevated),
    ) {
        HairlineDivider()
        NavigationBar(
            containerColor = palette.surfaceElevated,
            tonalElevation = 0.dp,
        ) {
            UecDestination.entries.forEach { dest ->
                val isSelected = selected == dest
                val iconColor = if (isSelected) palette.accent else palette.inkTertiary
                NavigationBarItem(
                    selected = isSelected,
                    onClick = { onSelect(dest) },
                    icon = {
                        DestinationIcon(destination = dest, color = iconColor)
                    },
                    label = {
                        Text(
                            text = dest.label,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = palette.accent,
                        selectedTextColor = palette.inkPrimary,
                        indicatorColor = palette.accentSoft,
                        unselectedIconColor = palette.inkTertiary,
                        unselectedTextColor = palette.inkSecondary,
                    ),
                )
            }
        }
    }
}

@Composable
private fun UecSideRail(
    selected: UecDestination,
    onSelect: (UecDestination) -> Unit,
) {
    val palette = UecPalette.current
    Row(modifier = Modifier.fillMaxHeight()) {
        NavigationRail(
            containerColor = palette.surfaceElevated,
        ) {
            UecDestination.entries.forEach { dest ->
                val isSelected = selected == dest
                val iconColor = if (isSelected) palette.accent else palette.inkTertiary
                NavigationRailItem(
                    selected = isSelected,
                    onClick = { onSelect(dest) },
                    icon = { DestinationIcon(destination = dest, color = iconColor) },
                    label = {
                        Text(
                            text = dest.label,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    },
                    colors = NavigationRailItemDefaults.colors(
                        selectedIconColor = palette.accent,
                        selectedTextColor = palette.inkPrimary,
                        indicatorColor = palette.accentSoft,
                        unselectedIconColor = palette.inkTertiary,
                        unselectedTextColor = palette.inkSecondary,
                    ),
                )
            }
        }
        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(palette.hairline),
        )
    }
}

@Composable
private fun DestinationIcon(
    destination: UecDestination,
    color: Color,
) {
    when (destination) {
        UecDestination.CONTROLS -> UecIcons.ControlsNav(color = color)
        UecDestination.DEVICES -> UecIcons.DevicesNav(color = color)
        UecDestination.DIAGNOSTICS -> UecIcons.DiagnosticsNav(color = color)
    }
}
