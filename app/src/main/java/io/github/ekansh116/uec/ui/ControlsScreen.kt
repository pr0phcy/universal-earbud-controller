package io.github.ekansh116.uec.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ekansh116.uec.input.AudioCompatibilityMode
import io.github.ekansh116.uec.mapping.MappedActionType
import io.github.ekansh116.uec.mapping.NormalizedTrigger
import io.github.ekansh116.uec.profile.DeviceIdentityResolver
import io.github.ekansh116.uec.profile.ProfileSelectionReason

@Composable
fun ControlsScreen(
    state: ControlsUiState,
    profileCallbacks: ProfileCallbacks,
    onSetUecActive: (Boolean) -> Unit,
    onSetMappingEnabled: (Boolean) -> Unit,
    onSetTriggerMapping: (NormalizedTrigger, MappedActionType) -> Unit,
    onResetDefaultMappings: () -> Unit,
    onSelectCompatibilityMode: (AudioCompatibilityMode) -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestPermissions: () -> Unit,
    onOpenDevicesTab: () -> Unit,
    onOpenThemeSelector: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = UecPalette.current
    val probe = state.mediaProbe
    val a11y = state.accessibility
    val config = state.mappingConfig
    val routes = state.bluetooth.activeAudioRoutes
    val primaryAudioRoute = remember(routes) {
        routes.maxByOrNull {
            DeviceIdentityResolver.transportFromAudioTypeLabel(it.typeLabel).routePriority
        }
    }
    val capabilityStatuses = remember(config, state.activeCapabilities) {
        state.activeCapabilities.resolveStatuses(config).associateBy { it.trigger }
    }

    var editingTrigger by remember { mutableStateOf<NormalizedTrigger?>(null) }
    var showProfileSwitcher by remember { mutableStateOf(false) }
    var creatingProfileForUnknown by remember { mutableStateOf(false) }

    val uecSwitchChecked = probe.serviceRunning && config.isEnabled
    val controllerStatus = remember(probe, a11y, config, primaryAudioRoute) {
        when {
            probe.lastError != null -> UecStatusTone.ERROR to "Listener Error"
            !probe.serviceRunning -> UecStatusTone.NEUTRAL to "Paused"
            !a11y.isServiceConnected -> UecStatusTone.ATTENTION to "Accessibility Off"
            !config.isEnabled -> UecStatusTone.ATTENTION to "Actions Paused"
            !probe.captureRunning -> UecStatusTone.ATTENTION to "Initializing"
            else -> UecStatusTone.OPERATIONAL to "Operational"
        }
    }

    val heroTitle = when {
        probe.lastError != null -> "Media listener failed"
        !probe.serviceRunning -> "Controller inactive"
        !a11y.isServiceConnected -> "Accessibility permission needed"
        !config.isEnabled -> "Mappings paused"
        primaryAudioRoute != null -> primaryAudioRoute.productName
        else -> "Listening passive or waiting for earbuds"
    }

    val heroSubtitle = when {
        probe.lastError != null -> probe.lastError
        !probe.serviceRunning -> "Enable UEC below to intercept earbud clicks and translate them into scroll and swipe actions."
        !a11y.isServiceConnected -> "UEC is listening, but Android Accessibility must be turned on to scroll apps."
        !config.isEnabled -> "Listener is running. Turn on action execution below to perform mapped gestures."
        primaryAudioRoute != null -> "Connected over ${primaryAudioRoute.typeLabel} • Routing mode: ${probe.compatibilityMode.label}"
        else -> "Listener active (${probe.compatibilityMode.label}) • Connect earbuds to begin controlling apps"
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            horizontal = UecSpacing.md,
            vertical = UecSpacing.md,
        ),
        verticalArrangement = Arrangement.spacedBy(UecSpacing.md),
    ) {
        // 1. Primary Hero Status & Quick Enable/Disable Strip
        item {
            EditorialContainer {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(UecSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(UecSpacing.sm),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        UecStatusBadge(
                            label = controllerStatus.second,
                            tone = controllerStatus.first,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = if (uecSwitchChecked) "Active" else "Off",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.inkSecondary,
                            )
                            EditorialSwitch(
                                checked = uecSwitchChecked,
                                onCheckedChange = onSetUecActive,
                            )
                        }
                    }

                    AnimatedContent(
                        targetState = heroTitle to heroSubtitle,
                        transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                        label = "heroStatusCopy",
                    ) { (title, subtitle) ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.headlineMedium,
                                color = palette.inkPrimary,
                            )
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkSecondary,
                            )
                        }
                    }
                }

                HairlineDivider()

                // Companion triad readouts
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenDevicesTab)
                        .padding(horizontal = UecSpacing.md, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Earbuds",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                        modifier = Modifier.padding(end = UecSpacing.sm),
                    )
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    ) {
                        UecStatusDot(
                            tone = if (primaryAudioRoute != null) UecStatusTone.OPERATIONAL else UecStatusTone.NEUTRAL,
                        )
                        Text(
                            text = primaryAudioRoute?.let { "${it.productName} • ${it.typeLabel}" }
                                ?: "No Bluetooth audio connected",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = palette.inkPrimary,
                            textAlign = TextAlign.End,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                HairlineDivider()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showProfileSwitcher = true }
                        .padding(horizontal = UecSpacing.md, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Active Profile",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                        modifier = Modifier.padding(end = UecSpacing.sm),
                    )
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    ) {
                        UecStatusDot(
                            tone = when (state.selectionReason) {
                                ProfileSelectionReason.AUTO_MATCHED_DEVICE -> UecStatusTone.OPERATIONAL
                                ProfileSelectionReason.UNKNOWN_DEVICE_FALLBACK -> UecStatusTone.ATTENTION
                                else -> UecStatusTone.NEUTRAL
                            },
                        )
                        Text(
                            text = "${state.activeProfile.displayName} • ${state.selectionReason.label}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = palette.inkPrimary,
                            textAlign = TextAlign.End,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                HairlineDivider()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenAccessibilitySettings)
                        .padding(horizontal = UecSpacing.md, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Accessibility Service",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        UecStatusDot(
                            tone = if (a11y.isServiceConnected) UecStatusTone.OPERATIONAL else UecStatusTone.ATTENTION,
                        )
                        Text(
                            text = if (a11y.isServiceConnected) "Connected" else "Enable in Settings",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = if (a11y.isServiceConnected) palette.inkPrimary else palette.statusWarn,
                        )
                    }
                }
            }
        }

        // 2. Contextual Attention Banners (only when action needed — no empty LazyColumn gaps)
        val showUnknownFallbackBanner = state.unmatchedConnectedDevice != null &&
            state.selectionReason == ProfileSelectionReason.UNKNOWN_DEVICE_FALLBACK
        if (!a11y.isServiceConnected || !state.bluetooth.hasBluetoothConnectPermission || !state.hasNotificationsPermission || showUnknownFallbackBanner) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(UecSpacing.sm)) {
                    AnimatedVisibility(
                        visible = showUnknownFallbackBanner,
                        enter = expandVertically(tween(200)) + fadeIn(tween(200)),
                        exit = shrinkVertically(tween(160)) + fadeOut(tween(140)),
                    ) {
                        val unknownName = state.unmatchedConnectedDevice?.labelOrFallback() ?: "Connected earbuds"
                        AttentionBanner(
                            title = "Unknown device using fallback",
                            description = "$unknownName has no dedicated profile yet. Active mappings use '${state.activeProfile.displayName}'.",
                            tone = UecStatusTone.ATTENTION,
                            actionLabel = "Create Profile",
                            onAction = { creatingProfileForUnknown = true },
                        )
                    }

                    AnimatedVisibility(
                        visible = !a11y.isServiceConnected,
                        enter = expandVertically(tween(200)) + fadeIn(tween(200)),
                        exit = shrinkVertically(tween(160)) + fadeOut(tween(140)),
                    ) {
                        AttentionBanner(
                            title = "Accessibility service required",
                            description = "Allow UEC Scroll & Gesture Engine in Android Accessibility Settings to scroll and swipe across apps.",
                            tone = UecStatusTone.ATTENTION,
                            actionLabel = "Open Settings",
                            onAction = onOpenAccessibilitySettings,
                        )
                    }

                    AnimatedVisibility(
                        visible = !state.bluetooth.hasBluetoothConnectPermission || !state.hasNotificationsPermission,
                        enter = expandVertically(tween(200)) + fadeIn(tween(200)),
                        exit = shrinkVertically(tween(160)) + fadeOut(tween(140)),
                    ) {
                        val missingSummary = buildList {
                            if (!state.bluetooth.hasBluetoothConnectPermission) add("Bluetooth Connect (shows paired devices)")
                            if (!state.hasNotificationsPermission) add("Notifications (shows active service indicator)")
                        }.joinToString(" and ")

                        AttentionBanner(
                            title = "Optional permissions missing",
                            description = missingSummary,
                            tone = UecStatusTone.NEUTRAL,
                            actionLabel = "Grant",
                            onAction = onRequestPermissions,
                        )
                    }
                }
            }
        }

        // 3. Input-to-Action Mapping Table
        item {
            EditorialSectionHeader(
                title = "Input Mappings • ${state.activeProfile.displayName}",
                trailing = {
                    TextButton(onClick = onResetDefaultMappings) {
                        Text(
                            text = "Reset defaults",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.inkSecondary,
                        )
                    }
                },
            )

            EditorialContainer {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = UecSpacing.md, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "INPUT",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkTertiary,
                    )
                    Text(
                        text = "ASSIGNED ACTION",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkTertiary,
                    )
                }
                HairlineDivider()

                NormalizedTrigger.entries.forEachIndexed { index, trigger ->
                    MappingRowItem(
                        trigger = trigger,
                        selectedAction = config.actionFor(trigger),
                        mappingEnabled = config.isEnabled,
                        capabilityStatus = capabilityStatuses[trigger],
                        onClick = { editingTrigger = trigger },
                    )
                    if (index < NormalizedTrigger.entries.lastIndex) {
                        HairlineDivider()
                    }
                }
            }
        }

        // 4. Essential Controls (Action execution toggle, Audio Routing Mode, Theme)
        item {
            EditorialSectionHeader(title = "Controller Preferences")

            EditorialContainer {
                SettingsToggleRow(
                    title = "Execute mapped actions",
                    subtitle = "Pause gesture output temporarily without stopping listener monitoring",
                    checked = config.isEnabled,
                    onCheckedChange = onSetMappingEnabled,
                )
                HairlineDivider()

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = UecSpacing.md, vertical = UecSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(UecSpacing.xs),
                ) {
                    Text(
                        text = "Audio Routing Compatibility",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = palette.inkPrimary,
                    )
                    Text(
                        text = compatibilityModeSummary(state.compatibilityMode),
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(UecSpacing.xs),
                    ) {
                        listOf(
                            AudioCompatibilityMode.OFF to "Passive",
                            AudioCompatibilityMode.AUDIO_FOCUS_ONLY to "Focus",
                        ).forEach { (mode, shortLabel) ->
                            CompatibilityOptionButton(
                                label = shortLabel,
                                selected = state.compatibilityMode == mode,
                                onClick = { onSelectCompatibilityMode(mode) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(UecSpacing.xs),
                    ) {
                        listOf(
                            AudioCompatibilityMode.SILENT_AUDIO_TRACK_ONLY to "Silent Track",
                            AudioCompatibilityMode.COMBINED to "Combined",
                        ).forEach { (mode, shortLabel) ->
                            CompatibilityOptionButton(
                                label = shortLabel,
                                selected = state.compatibilityMode == mode,
                                onClick = { onSelectCompatibilityMode(mode) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                HairlineDivider()

                SettingsNavigationRow(
                    title = "Appearance",
                    subtitle = state.themePreference.subtitle,
                    valueLabel = state.themePreference.label,
                    onClick = onOpenThemeSelector,
                )
            }
        }

        item {
            Spacer(modifier = Modifier.height(UecSpacing.md))
        }
    }

    editingTrigger?.let { trigger ->
        ActionSelectorBottomSheet(
            trigger = trigger,
            currentAction = config.actionFor(trigger),
            onSelectAction = { action -> onSetTriggerMapping(trigger, action) },
            onDismiss = { editingTrigger = null },
        )
    }

    if (showProfileSwitcher) {
        ActiveProfileSwitcherSheet(
            profiles = state.availableProfiles,
            activeProfile = state.activeProfile,
            selectionReason = state.selectionReason,
            onSelectProfile = profileCallbacks.onSelectProfile,
            onManageProfiles = onOpenDevicesTab,
            onDismiss = { showProfileSwitcher = false },
        )
    }

    if (creatingProfileForUnknown) {
        ProfileEditorBottomSheet(
            editingProfile = null,
            prefilledIdentity = state.unmatchedConnectedDevice,
            availableProfilesForTemplate = state.availableProfiles,
            connectedIdentities = state.bluetooth.connectedIdentities,
            bondedIdentities = state.bluetooth.bondedDevices.map { it.identity },
            onCreateProfile = profileCallbacks.onCreateProfile,
            onUpdateProfile = profileCallbacks.onUpdateProfile,
            onDismiss = { creatingProfileForUnknown = false },
        )
    }
}

@Composable
private fun CompatibilityOptionButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = UecPalette.current
    Surface(
        modifier = modifier
            .height(40.dp)
            .clickable(onClick = onClick),
        shape = MaterialTheme.shapes.small,
        color = if (selected) palette.accentSoft else palette.surfaceSubtle,
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) palette.accent.copy(alpha = 0.55f) else palette.hairline,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = UecSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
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

private fun compatibilityModeSummary(mode: AudioCompatibilityMode): String = when (mode) {
    AudioCompatibilityMode.OFF ->
        "Passive mode avoids holding audio focus or silent playback; Android only sends media keys while no other media app is prioritized."
    AudioCompatibilityMode.AUDIO_FOCUS_ONLY ->
        "Requests standard audio focus so media keys prefer UEC while keeping silent audio off."
    AudioCompatibilityMode.SILENT_AUDIO_TRACK_ONLY ->
        "Plays a silent PCM audio track without taking audio focus, preserving AVRCP routing across non-media apps."
    AudioCompatibilityMode.COMBINED ->
        "Holds audio focus and runs a silent PCM track for maximum routing priority across foreground apps (pauses other audio)."
}
