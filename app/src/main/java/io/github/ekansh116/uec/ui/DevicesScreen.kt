package io.github.ekansh116.uec.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.unit.dp
import io.github.ekansh116.uec.input.AudioRouteInfo
import io.github.ekansh116.uec.input.BondedBluetoothDeviceInfo
import io.github.ekansh116.uec.profile.DeviceCapabilities
import io.github.ekansh116.uec.profile.DeviceIdentity
import io.github.ekansh116.uec.profile.DeviceProfile
import io.github.ekansh116.uec.profile.DeviceProfileMatcher
import io.github.ekansh116.uec.profile.ProfileSelectionReason

@Composable
fun DevicesScreen(
    state: DevicesUiState,
    profileCallbacks: ProfileCallbacks,
    onRequestPermissions: () -> Unit,
    onInspectGatt: (BondedBluetoothDeviceInfo) -> Unit,
    onDisconnectGatt: () -> Unit,
    onReadCharacteristic: (String, String) -> Unit,
    onToggleGattNotify: (String, String, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = UecPalette.current
    val routes = state.bluetooth.activeAudioRoutes
    val bonded = state.bluetooth.bondedDevices
    val activeRouteNames = routes.map { it.productName.lowercase() }.toSet()
    val activeRouteKeys = routes.mapNotNull { it.identity.stableKey }.toSet()

    var inspectingProfileId by remember { mutableStateOf<String?>(null) }
    var showCreateEditor by remember { mutableStateOf(false) }
    var prefilledCreateIdentity by remember { mutableStateOf<DeviceIdentity?>(null) }
    var editingProfile by remember { mutableStateOf<DeviceProfile?>(null) }
    var deleteConfirmProfile by remember { mutableStateOf<DeviceProfile?>(null) }

    val inspectingProfile = inspectingProfileId?.let { id ->
        state.profiles.firstOrNull { it.id == id }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            horizontal = UecSpacing.md,
            vertical = UecSpacing.md,
        ),
        verticalArrangement = Arrangement.spacedBy(UecSpacing.md),
    ) {
        // 0. Unknown-Device Fallback Alert (when connected device has no dedicated profile)
        state.unmatchedConnectedDevice?.let { unknownDevice ->
            item {
                val label = unknownDevice.labelOrFallback()
                val fallbackActive = state.selectionReason == ProfileSelectionReason.UNKNOWN_DEVICE_FALLBACK
                AttentionBanner(
                    title = if (fallbackActive) {
                        "Unknown device • Using fallback profile"
                    } else {
                        "Connected device has no dedicated profile"
                    },
                    description = "$label (${unknownDevice.identifierSource.label}) is not bound to any saved profile. " +
                        "Active mappings currently use '${state.activeProfile.displayName}'.",
                    tone = UecStatusTone.ATTENTION,
                    actionLabel = "Create Profile",
                    onAction = {
                        prefilledCreateIdentity = unknownDevice
                        showCreateEditor = true
                    },
                )
            }
        }

        // 1. Device Profiles Management
        item {
            EditorialSectionHeader(
                title = "Device Profiles (${state.profiles.size})",
                trailing = {
                    TextButton(
                        onClick = {
                            prefilledCreateIdentity = state.unmatchedConnectedDevice
                            showCreateEditor = true
                        },
                    ) {
                        Text(
                            text = "+ New Profile",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.accent,
                        )
                    }
                },
            )

            Column(verticalArrangement = Arrangement.spacedBy(UecSpacing.xs)) {
                state.profiles.forEach { profile ->
                    val caps = state.capabilitiesByProfileId[profile.id] ?: DeviceCapabilities.empty()
                    val isActive = profile.id == state.activeProfile.id
                    ProfileListCard(
                        profile = profile,
                        capabilities = caps,
                        isActive = isActive,
                        onInspectDetails = { inspectingProfileId = profile.id },
                        onActivate = { profileCallbacks.onSelectProfile(profile.id) },
                    )
                }
            }
        }

        // 1b. Active Profile Summary Card
        item {
            val activeCaps = state.capabilitiesByProfileId[state.activeProfile.id] ?: DeviceCapabilities.empty()
            val statuses = remember(state.activeProfile.mappingConfig, activeCaps) {
                activeCaps.resolveStatuses(state.activeProfile.mappingConfig)
            }
            EditorialSectionHeader(
                title = "Active Profile Snapshot",
                trailing = {
                    TextButton(onClick = { inspectingProfileId = state.activeProfile.id }) {
                        Text(
                            text = "Configure",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.inkSecondary,
                        )
                    }
                },
            )
            EditorialContainer(subtleBackground = true) {
                SpecKeyValueRow(
                    label = "Active Profile",
                    value = state.activeProfile.displayName,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Selection Mode",
                    value = state.selectionReason.label,
                    tone = when (state.selectionReason) {
                        ProfileSelectionReason.AUTO_MATCHED_DEVICE -> UecStatusTone.OPERATIONAL
                        ProfileSelectionReason.UNKNOWN_DEVICE_FALLBACK -> UecStatusTone.ATTENTION
                        else -> UecStatusTone.NEUTRAL
                    },
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Device Identity",
                    value = state.activeProfile.deviceIdentity?.displaySummary() ?: "Fallback / Unbound",
                    isMonospace = state.activeProfile.deviceIdentity?.hasStableKey == true,
                )
                statuses.forEach { status ->
                    HairlineDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = UecSpacing.md, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = triggerEditorialName(status.trigger),
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkSecondary,
                            )
                            CapabilityStatusTag(status = status)
                        }
                        Text(
                            text = status.mappedAction.label,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = palette.inkPrimary,
                        )
                    }
                }
            }
        }

        // 2. Active Connected Audio Devices
        item {
            EditorialSectionHeader(
                title = "Connected Audio",
                trailing = {
                    UecStatusBadge(
                        label = if (routes.isNotEmpty()) "${routes.size} active" else "Disconnected",
                        tone = if (routes.isNotEmpty()) UecStatusTone.OPERATIONAL else UecStatusTone.NEUTRAL,
                    )
                },
            )

            if (routes.isEmpty()) {
                EmptyStatePanel(
                    title = "No Bluetooth audio device connected",
                    description = "Connect your earbuds in Android Bluetooth settings. Connected A2DP, SCO/HFP, or BLE Headset audio routes appear here automatically.",
                    actionLabel = if (!state.bluetooth.hasBluetoothConnectPermission) "Grant Bluetooth Connect" else null,
                    onAction = if (!state.bluetooth.hasBluetoothConnectPermission) onRequestPermissions else null,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(UecSpacing.sm)) {
                    routes.forEach { route ->
                        val matchedBonded = bonded.firstOrNull { candidate ->
                            (route.identity.hasStableKey &&
                                candidate.identity.stableKey == route.identity.stableKey) ||
                                candidate.name.equals(route.productName, ignoreCase = true)
                        }
                        val matchedProfile = DeviceProfileMatcher.findBestMatch(
                            profiles = state.profiles,
                            connectedDevice = route.identity,
                        ).profile
                        ActiveRouteDetailCard(
                            route = route,
                            matchedBonded = matchedBonded,
                            matchedProfile = matchedProfile,
                            fallbackProfileName = state.activeProfile.displayName,
                            onCreateProfile = if (matchedProfile == null) {
                                {
                                    prefilledCreateIdentity = route.identity
                                    showCreateEditor = true
                                }
                            } else null,
                        )
                    }
                }
            }
        }

        // 3. Paired / Bonded Bluetooth Devices
        item {
            EditorialSectionHeader(
                title = "Paired Devices",
                trailing = if (state.bluetooth.hasBluetoothConnectPermission && bonded.isNotEmpty()) {
                    {
                        Text(
                            text = "${bonded.size} bonded",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.inkSecondary,
                        )
                    }
                } else null,
            )

            if (!state.bluetooth.hasBluetoothConnectPermission) {
                AttentionBanner(
                    title = "Bluetooth Connect permission required",
                    description = "Needed to read paired device names, radio types (Classic/BLE), and perform read-only GATT service discovery.",
                    tone = UecStatusTone.ATTENTION,
                    actionLabel = "Grant",
                    onAction = onRequestPermissions,
                )
            } else if (bonded.isEmpty()) {
                EmptyStatePanel(
                    title = "No paired devices found",
                    description = "Pair an audio device with Android to inspect its radio profile and available BLE GATT characteristics.",
                )
            } else {
                EditorialContainer {
                    bonded.forEachIndexed { index, device ->
                        val isAudioActive = (device.identity.stableKey != null &&
                            device.identity.stableKey in activeRouteKeys) ||
                            device.name.lowercase() in activeRouteNames
                        val isGattTarget = state.gatt.targetDeviceAddress == device.address
                        val matchedProfile = DeviceProfileMatcher.findBestMatch(
                            profiles = state.profiles,
                            connectedDevice = device.identity,
                        ).profile
                        BondedDeviceRow(
                            device = device,
                            isAudioActive = isAudioActive,
                            isGattTarget = isGattTarget,
                            matchedProfile = matchedProfile,
                            onCreateProfile = {
                                prefilledCreateIdentity = device.identity
                                showCreateEditor = true
                            },
                            onInspectGatt = { onInspectGatt(device) },
                        )
                        if (index < bonded.lastIndex) {
                            HairlineDivider()
                        }
                    }
                }
            }
        }

        // 3. Active Read-Only BLE GATT Inspection Session
        item {
            AnimatedVisibility(
                visible = state.gatt.targetDeviceAddress != null,
                enter = expandVertically(tween(200)) + fadeIn(tween(200)),
                exit = shrinkVertically(tween(150)) + fadeOut(tween(120)),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(UecSpacing.xs)) {
                    EditorialSectionHeader(
                        title = "Read-Only BLE GATT Inspection",
                        trailing = {
                            TextButton(onClick = onDisconnectGatt) {
                                Text(
                                    text = "Close GATT",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = palette.inkSecondary,
                                )
                            }
                        },
                    )
                    EditorialContainer(subtleBackground = true) {
                        SpecKeyValueRow(
                            label = "Target Device",
                            value = state.gatt.targetDeviceName ?: "—",
                        )
                        HairlineDivider()
                        SpecKeyValueRow(
                            label = "Address",
                            value = state.gatt.targetDeviceAddress ?: "—",
                            isMonospace = true,
                        )
                        HairlineDivider()
                        SpecKeyValueRow(
                            label = "GATT State",
                            value = "${state.gatt.connectionState} (${state.gatt.services.size} services)",
                            isMonospace = true,
                            tone = if (state.gatt.lastError != null) UecStatusTone.ERROR else UecStatusTone.NEUTRAL,
                        )
                        state.gatt.lastError?.let { err ->
                            HairlineDivider()
                            SpecKeyValueRow(
                                label = "Error",
                                value = err,
                                isMonospace = true,
                                tone = UecStatusTone.ERROR,
                            )
                        }
                    }
                }
            }
        }

        if (state.gatt.targetDeviceAddress != null && state.gatt.services.isNotEmpty()) {
            items(state.gatt.services, key = { it.uuid }) { service ->
                EditorialContainer {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = UecSpacing.md, vertical = UecSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = if (service.isPrimary) "PRIMARY SERVICE" else "SECONDARY SERVICE",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.inkTertiary,
                        )
                        Text(
                            text = service.uuid,
                            style = UecMonoBodyStyle,
                            fontWeight = FontWeight.Medium,
                            color = palette.inkPrimary,
                        )
                    }
                    service.characteristics.forEach { ch ->
                        HairlineDivider()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = UecSpacing.md, vertical = UecSpacing.sm),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = ch.characteristicUuid,
                                style = UecMonoBodyStyle,
                                color = palette.inkPrimary,
                            )
                            Text(
                                text = "Properties: ${ch.propertiesLabel}" +
                                    (ch.lastReadHex?.let { " • Hex: $it" } ?: ""),
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkSecondary,
                            )
                            if (ch.isReadable || ch.isNotifiable) {
                                Row(horizontalArrangement = Arrangement.spacedBy(UecSpacing.xs)) {
                                    if (ch.isReadable) {
                                        OutlinedButton(
                                            onClick = { onReadCharacteristic(ch.serviceUuid, ch.characteristicUuid) },
                                        ) {
                                            Text("Read", style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                    if (ch.isNotifiable) {
                                        OutlinedButton(
                                            onClick = {
                                                onToggleGattNotify(
                                                    ch.serviceUuid,
                                                    ch.characteristicUuid,
                                                    !ch.isSubscribed,
                                                )
                                            },
                                        ) {
                                            Text(
                                                text = if (ch.isSubscribed) "Unsubscribe" else "Subscribe",
                                                style = MaterialTheme.typography.labelMedium,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Developer HCI Snoop Guidance
        item {
            EditorialSectionHeader(title = "Protocol Capture Guidance")
            EditorialContainer(subtleBackground = true) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(UecSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Bluetooth HCI Snoop Log (Non-Root Developer Settings)",
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.inkPrimary,
                    )
                    Text(
                        text = "1. Open Android Settings → Developer Options → Enable Bluetooth HCI snoop log.\n" +
                            "2. Toggle Bluetooth off and on, connect earbuds, and tap controls.\n" +
                            "3. Capture a full bug report in Developer Options to inspect btsnoop_hci.log.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                }
            }
            Spacer(modifier = Modifier.height(UecSpacing.md))
        }
    }

    inspectingProfile?.let { profile ->
        val caps = state.capabilitiesByProfileId[profile.id] ?: DeviceCapabilities.empty()
        val isActive = profile.id == state.activeProfile.id
        ProfileDetailsBottomSheet(
            profile = profile,
            capabilities = caps,
            isActive = isActive,
            selectionReason = if (isActive) state.selectionReason else null,
            onSelectActive = { profileCallbacks.onSelectProfile(profile.id) },
            onEditMetadata = { editingProfile = profile },
            onDuplicate = {
                profileCallbacks.onDuplicateProfile(profile.id, null, false, false)
            },
            onRequestDelete = { deleteConfirmProfile = profile },
            onSetMappingEnabled = { enabled ->
                profileCallbacks.onSetProfileMappingEnabled(profile.id, enabled)
            },
            onSetTriggerMapping = { trigger, action ->
                profileCallbacks.onSetProfileTriggerMapping(profile.id, trigger, action)
            },
            onResetMappings = { profileCallbacks.onResetProfileMappings(profile.id) },
            onResetCapabilities = { profileCallbacks.onResetProfileCapabilities(profile.id) },
            onDismiss = { inspectingProfileId = null },
        )
    }

    if (showCreateEditor || editingProfile != null) {
        ProfileEditorBottomSheet(
            editingProfile = editingProfile,
            prefilledIdentity = if (editingProfile == null) prefilledCreateIdentity else null,
            availableProfilesForTemplate = state.profiles,
            connectedIdentities = state.bluetooth.connectedIdentities,
            bondedIdentities = bonded.map { it.identity },
            onCreateProfile = profileCallbacks.onCreateProfile,
            onUpdateProfile = profileCallbacks.onUpdateProfile,
            onDismiss = {
                showCreateEditor = false
                prefilledCreateIdentity = null
                editingProfile = null
            },
        )
    }

    deleteConfirmProfile?.let { target ->
        DeleteProfileConfirmationDialog(
            profile = target,
            onConfirmDelete = {
                profileCallbacks.onDeleteProfile(target.id)
                if (inspectingProfileId == target.id) {
                    inspectingProfileId = null
                }
                deleteConfirmProfile = null
            },
            onDismiss = { deleteConfirmProfile = null },
        )
    }
}

@Composable
private fun ActiveRouteDetailCard(
    route: AudioRouteInfo,
    matchedBonded: BondedBluetoothDeviceInfo?,
    matchedProfile: DeviceProfile?,
    fallbackProfileName: String,
    onCreateProfile: (() -> Unit)?,
) {
    val palette = UecPalette.current
    EditorialContainer {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = UecSpacing.md, vertical = UecSpacing.sm),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = route.productName,
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.inkPrimary,
                )
                Text(
                    text = "${route.typeLabel} audio route",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                )
            }
            UecStatusBadge(
                label = "Connected",
                tone = UecStatusTone.OPERATIONAL,
            )
        }

        HairlineDivider()
        SpecKeyValueRow(
            label = "Transport Profile",
            value = route.typeLabel,
        )
        HairlineDivider()
        SpecKeyValueRow(
            label = "Device Identity",
            value = route.identity.shortFingerprint()?.let { "${route.identity.identifierSource.label} (#$it)" }
                ?: route.identity.identifierSource.label,
            isMonospace = route.identity.hasStableKey,
        )
        HairlineDivider()
        SpecKeyValueRow(
            label = "Assigned Profile",
            value = matchedProfile?.displayName ?: "Fallback ($fallbackProfileName)",
            tone = if (matchedProfile != null) UecStatusTone.OPERATIONAL else UecStatusTone.ATTENTION,
        )
        HairlineDivider()
        SpecKeyValueRow(
            label = "Supported Input Channel",
            value = factualInputSupportForRoute(route.typeLabel),
        )
        HairlineDivider()
        SpecKeyValueRow(
            label = "Audio Endpoint",
            value = if (route.isSink) "Output Sink (id=${route.id})" else "Route id=${route.id}",
            isMonospace = true,
        )
        if (matchedBonded != null) {
            HairlineDivider()
            SpecKeyValueRow(
                label = "Radio / Address",
                value = "${matchedBonded.deviceTypeLabel} • ${matchedBonded.address}",
                isMonospace = true,
            )
        }
        if (onCreateProfile != null) {
            HairlineDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = UecSpacing.md, vertical = UecSpacing.xs),
                horizontalArrangement = Arrangement.End,
            ) {
                OutlinedButton(onClick = onCreateProfile) {
                    Text("Create Profile for Device", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun BondedDeviceRow(
    device: BondedBluetoothDeviceInfo,
    isAudioActive: Boolean,
    isGattTarget: Boolean,
    matchedProfile: DeviceProfile?,
    onCreateProfile: () -> Unit,
    onInspectGatt: () -> Unit,
) {
    val palette = UecPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 64.dp)
            .padding(horizontal = UecSpacing.md, vertical = UecSpacing.sm),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = UecSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = device.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = palette.inkPrimary,
                )
                if (isAudioActive) {
                    UecStatusBadge(label = "Active", tone = UecStatusTone.OPERATIONAL)
                }
            }
            Text(
                text = "${device.deviceTypeLabel} • ${device.bondStateLabel}" +
                    (matchedProfile?.let { " • Profile: ${it.displayName}" } ?: " • No profile"),
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkSecondary,
            )
            Text(
                text = device.address,
                style = UecMonoLabelStyle,
                color = palette.inkTertiary,
            )
        }

        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            OutlinedButton(onClick = onInspectGatt) {
                Text(
                    text = if (isGattTarget) "Re-scan GATT" else "Inspect GATT",
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            if (matchedProfile == null) {
                TextButton(onClick = onCreateProfile) {
                    Text(
                        text = "+ Profile",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.accent,
                    )
                }
            }
        }
    }
}

private fun factualInputSupportForRoute(typeLabel: String): String = when (typeLabel) {
    "A2DP" -> "AVRCP media buttons when MediaSession holds routing priority"
    "SCO/HFP" -> "Hands-free voice & HFP vendor/call control channel"
    "BLE Headset", "BLE Speaker" -> "LE Audio route; standard MediaSession button events"
    else -> "Standard Android media button delivery"
}
