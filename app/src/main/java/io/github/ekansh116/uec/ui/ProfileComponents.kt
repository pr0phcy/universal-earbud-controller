package io.github.ekansh116.uec.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.ekansh116.uec.mapping.MappedActionType
import io.github.ekansh116.uec.mapping.NormalizedTrigger
import io.github.ekansh116.uec.profile.DeviceCapabilities
import io.github.ekansh116.uec.profile.DeviceIdentity
import io.github.ekansh116.uec.profile.DeviceIdentityReference
import io.github.ekansh116.uec.profile.DeviceProfile
import io.github.ekansh116.uec.profile.ProfileSelectionReason
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class ProfileDeviceChoice(
    val label: String,
    val subtitle: String,
    val reference: DeviceIdentityReference?,
)

@Immutable
data class ProfileCallbacks(
    val onSelectProfile: (String) -> Unit,
    val onCreateProfile: (
        displayName: String,
        deviceIdentity: DeviceIdentityReference?,
        copyFromProfileId: String?,
        notes: String,
        autoActivateOnConnect: Boolean,
        activateImmediately: Boolean,
    ) -> Unit,
    val onUpdateProfile: (
        profileId: String,
        displayName: String,
        notes: String,
        autoActivateOnConnect: Boolean,
        deviceIdentity: DeviceIdentityReference?,
    ) -> Unit,
    val onDuplicateProfile: (
        profileId: String,
        newDisplayName: String?,
        preserveDeviceBinding: Boolean,
        activateImmediately: Boolean,
    ) -> Unit,
    val onDeleteProfile: (String) -> Unit,
    val onSetProfileMappingEnabled: (String, Boolean) -> Unit,
    val onSetProfileTriggerMapping: (String, NormalizedTrigger, MappedActionType) -> Unit,
    val onResetProfileMappings: (String) -> Unit,
    val onResetProfileCapabilities: (String) -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActiveProfileSwitcherSheet(
    profiles: List<DeviceProfile>,
    activeProfile: DeviceProfile,
    selectionReason: ProfileSelectionReason,
    onSelectProfile: (String) -> Unit,
    onManageProfiles: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = UecPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surfaceElevated,
        contentColor = palette.inkPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = UecSpacing.lg)
                .padding(bottom = UecSpacing.xl),
        ) {
            Text(
                text = "Active Device Profile",
                style = MaterialTheme.typography.titleLarge,
                color = palette.inkPrimary,
            )
            Spacer(modifier = Modifier.height(UecSpacing.xxs))
            Text(
                text = "Current mode: ${selectionReason.label}",
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkSecondary,
            )
            Spacer(modifier = Modifier.height(UecSpacing.md))
            HairlineDivider()

            profiles.forEachIndexed { index, profile ->
                val isSelected = profile.id == activeProfile.id
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 58.dp)
                        .clickable {
                            onSelectProfile(profile.id)
                            onDismiss()
                        }
                        .padding(vertical = UecSpacing.sm),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = UecSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = profile.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                color = palette.inkPrimary,
                            )
                            if (profile.isDefaultFallback) {
                                UecStatusBadge(label = "Fallback", tone = UecStatusTone.NEUTRAL)
                            }
                        }
                        val sub = profile.deviceIdentity?.displaySummary()
                            ?: if (profile.isDefaultFallback) {
                                "Used when no device profile matches"
                            } else {
                                "Unbound manual profile"
                            }
                        Text(
                            text = sub,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary,
                        )
                    }
                    if (isSelected) {
                        UecIcons.CheckMark(color = palette.statusOk, size = 18.dp)
                    }
                }
                if (index < profiles.lastIndex) {
                    HairlineDivider()
                }
            }

            Spacer(modifier = Modifier.height(UecSpacing.md))
            OutlinedButton(
                onClick = {
                    onDismiss()
                    onManageProfiles()
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Manage Profiles & Capabilities")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileEditorBottomSheet(
    editingProfile: DeviceProfile?,
    prefilledIdentity: DeviceIdentity?,
    availableProfilesForTemplate: List<DeviceProfile>,
    connectedIdentities: List<DeviceIdentity>,
    bondedIdentities: List<DeviceIdentity>,
    onCreateProfile: (
        displayName: String,
        deviceIdentity: DeviceIdentityReference?,
        copyFromProfileId: String?,
        notes: String,
        autoActivateOnConnect: Boolean,
        activateImmediately: Boolean,
    ) -> Unit,
    onUpdateProfile: (
        profileId: String,
        displayName: String,
        notes: String,
        autoActivateOnConnect: Boolean,
        deviceIdentity: DeviceIdentityReference?,
    ) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = UecPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isCreate = editingProfile == null
    val isDefaultFallback = editingProfile?.isDefaultFallback == true

    val initialIdentityRef = when {
        editingProfile != null -> editingProfile.deviceIdentity
        prefilledIdentity != null -> prefilledIdentity.toReference()
        else -> null
    }

    var displayName by remember(editingProfile, prefilledIdentity) {
        mutableStateOf(
            editingProfile?.displayName
                ?: prefilledIdentity?.displayName
                ?: ""
        )
    }
    var notes by remember(editingProfile) {
        mutableStateOf(editingProfile?.metadata?.notes.orEmpty())
    }
    var autoActivate by remember(editingProfile) {
        mutableStateOf(editingProfile?.metadata?.autoActivateOnConnect ?: true)
    }
    var activateImmediately by remember(editingProfile, prefilledIdentity) {
        mutableStateOf(prefilledIdentity != null)
    }
    var copyFromProfileId by remember(editingProfile) {
        mutableStateOf<String?>(DeviceProfile.DEFAULT_PROFILE_ID)
    }
    var selectedIdentity by remember(editingProfile, prefilledIdentity) {
        mutableStateOf(initialIdentityRef)
    }

    val deviceChoices = remember(connectedIdentities, bondedIdentities, initialIdentityRef) {
        buildDeviceBindingChoices(
            connected = connectedIdentities,
            bonded = bondedIdentities,
            currentSelection = initialIdentityRef,
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surfaceElevated,
        contentColor = palette.inkPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = UecSpacing.lg)
                .padding(bottom = UecSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(UecSpacing.sm),
        ) {
            Text(
                text = if (isCreate) "Create Device Profile" else "Edit Profile",
                style = MaterialTheme.typography.titleLarge,
                color = palette.inkPrimary,
            )
            Text(
                text = if (isDefaultFallback) {
                    "Customize the built-in fallback profile used when unknown earbuds connect."
                } else {
                    "Bind a Bluetooth identity reference and configure profile metadata."
                },
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkSecondary,
            )

            OutlinedTextField(
                value = displayName,
                onValueChange = { displayName = it },
                label = { Text("Profile Name") },
                placeholder = { Text("e.g., Pixel Buds Pro") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = notes,
                onValueChange = { notes = it },
                label = { Text("Notes (optional)") },
                placeholder = { Text("Firmware gesture notes or usage context") },
                maxLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )

            if (!isDefaultFallback) {
                EditorialSectionHeader(title = "Bound Bluetooth Device")
                EditorialContainer(subtleBackground = true) {
                    deviceChoices.forEachIndexed { index, choice ->
                        val selected = sameIdentityBinding(selectedIdentity, choice.reference)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedIdentity = choice.reference
                                    if (displayName.isBlank() && choice.reference?.lastKnownDeviceName != null) {
                                        displayName = choice.reference.lastKnownDeviceName
                                    }
                                }
                                .padding(horizontal = UecSpacing.md, vertical = UecSpacing.sm),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = UecSpacing.sm),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = choice.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = palette.inkPrimary,
                                )
                                Text(
                                    text = choice.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkSecondary,
                                )
                            }
                            if (selected) {
                                UecIcons.CheckMark(color = palette.statusOk, size = 18.dp)
                            }
                        }
                        if (index < deviceChoices.lastIndex) {
                            HairlineDivider()
                        }
                    }
                }

                EditorialContainer(subtleBackground = true) {
                    SettingsToggleRow(
                        title = "Auto-activate when connected",
                        subtitle = "Automatically switch to this profile when matching earbuds connect",
                        checked = autoActivate,
                        onCheckedChange = { autoActivate = it },
                    )
                }
            }

            if (isCreate) {
                EditorialSectionHeader(title = "Initial Mappings")
                EditorialContainer(subtleBackground = true) {
                    availableProfilesForTemplate.forEachIndexed { index, template ->
                        val selected = copyFromProfileId == template.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { copyFromProfileId = template.id }
                                .padding(horizontal = UecSpacing.md, vertical = UecSpacing.sm),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Copy mappings from ${template.displayName}",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = palette.inkPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            if (selected) {
                                UecIcons.CheckMark(color = palette.statusOk, size = 16.dp)
                            }
                        }
                        if (index < availableProfilesForTemplate.lastIndex) {
                            HairlineDivider()
                        }
                    }
                }

                EditorialContainer(subtleBackground = true) {
                    SettingsToggleRow(
                        title = "Set as active profile now",
                        subtitle = "Apply these mappings immediately upon creation",
                        checked = activateImmediately,
                        onCheckedChange = { activateImmediately = it },
                    )
                }
            }

            Spacer(modifier = Modifier.height(UecSpacing.xs))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(UecSpacing.xs),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Cancel")
                }
                Button(
                    onClick = {
                        val effectiveName = displayName.trim().ifBlank {
                            selectedIdentity?.lastKnownDeviceName ?: "Unnamed Profile"
                        }
                        if (isCreate) {
                            onCreateProfile(
                                effectiveName,
                                selectedIdentity,
                                copyFromProfileId,
                                notes,
                                autoActivate,
                                activateImmediately,
                            )
                        } else {
                            onUpdateProfile(
                                editingProfile!!.id,
                                effectiveName,
                                notes,
                                autoActivate,
                                selectedIdentity,
                            )
                        }
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (isCreate) "Create Profile" else "Save Changes")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileDetailsBottomSheet(
    profile: DeviceProfile,
    capabilities: DeviceCapabilities,
    isActive: Boolean,
    selectionReason: ProfileSelectionReason?,
    onSelectActive: () -> Unit,
    onEditMetadata: () -> Unit,
    onDuplicate: () -> Unit,
    onRequestDelete: () -> Unit,
    onSetMappingEnabled: (Boolean) -> Unit,
    onSetTriggerMapping: (NormalizedTrigger, MappedActionType) -> Unit,
    onResetMappings: () -> Unit,
    onResetCapabilities: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = UecPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var editingTrigger by remember { mutableStateOf<NormalizedTrigger?>(null) }
    val statuses = remember(profile.mappingConfig, capabilities) {
        capabilities.resolveStatuses(profile.mappingConfig)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surfaceElevated,
        contentColor = palette.inkPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = UecSpacing.lg)
                .padding(bottom = UecSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(UecSpacing.sm),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = profile.displayName,
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.inkPrimary,
                    )
                    Text(
                        text = profile.deviceIdentity?.displaySummary()
                            ?: if (profile.isDefaultFallback) "Built-in Fallback Profile" else "Unbound Profile",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                }
                if (isActive) {
                    UecStatusBadge(label = "Active", tone = UecStatusTone.OPERATIONAL)
                } else if (profile.isDefaultFallback) {
                    UecStatusBadge(label = "Fallback", tone = UecStatusTone.NEUTRAL)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(UecSpacing.xs),
            ) {
                if (!isActive) {
                    Button(
                        onClick = onSelectActive,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Activate", maxLines = 1)
                    }
                }
                OutlinedButton(
                    onClick = onEditMetadata,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Edit", maxLines = 1)
                }
                OutlinedButton(
                    onClick = onDuplicate,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Duplicate", maxLines = 1)
                }
            }

            EditorialSectionHeader(title = "Profile Details")
            EditorialContainer(subtleBackground = true) {
                SpecKeyValueRow(label = "Profile ID", value = profile.id, isMonospace = true)
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Status",
                    value = if (isActive) {
                        "Active (${selectionReason?.label ?: "Selected"})"
                    } else {
                        "Inactive"
                    },
                    tone = if (isActive) UecStatusTone.OPERATIONAL else UecStatusTone.NEUTRAL,
                )
                HairlineDivider()
                SpecKeyValueRow(label = "Origin", value = profile.metadata.origin.label)
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Device Identity",
                    value = profile.deviceIdentity?.displaySummary() ?: "None (Fallback / Unbound)",
                    isMonospace = profile.deviceIdentity?.hasStableKey == true,
                )
                if (!profile.isDefaultFallback) {
                    HairlineDivider()
                    SpecKeyValueRow(
                        label = "Auto-activate",
                        value = if (profile.metadata.autoActivateOnConnect) "On connect" else "Manual only",
                    )
                }
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Created",
                    value = formatProfileTimestamp(profile.createdAtMs),
                    isMonospace = true,
                )
                HairlineDivider()
                SpecKeyValueRow(
                    label = "Modified",
                    value = formatProfileTimestamp(profile.updatedAtMs),
                    isMonospace = true,
                )
                if (profile.metadata.notes.isNotBlank()) {
                    HairlineDivider()
                    SpecKeyValueRow(label = "Notes", value = profile.metadata.notes)
                }
            }

            EditorialSectionHeader(
                title = "Mappings & Observed Capabilities",
                trailing = {
                    TextButton(onClick = onResetMappings) {
                        Text(
                            text = "Reset mappings",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.inkSecondary,
                        )
                    }
                },
            )
            EditorialContainer(subtleBackground = true) {
                SettingsToggleRow(
                    title = "Execute mapped actions",
                    subtitle = "Enable action dispatch when this profile is active",
                    checked = profile.mappingConfig.isEnabled,
                    onCheckedChange = onSetMappingEnabled,
                )
                statuses.forEach { status ->
                    HairlineDivider()
                    MappingRowItem(
                        trigger = status.trigger,
                        selectedAction = status.mappedAction,
                        mappingEnabled = profile.mappingConfig.isEnabled,
                        capabilityStatus = status,
                        onClick = { editingTrigger = status.trigger },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onResetCapabilities) {
                    Text(
                        text = "Clear Observed Capabilities",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.inkSecondary,
                    )
                }
                if (!profile.isDefaultFallback) {
                    TextButton(onClick = onRequestDelete) {
                        Text(
                            text = "Delete Profile",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.statusError,
                        )
                    }
                }
            }
        }
    }

    editingTrigger?.let { trigger ->
        ActionSelectorBottomSheet(
            trigger = trigger,
            currentAction = profile.mappingConfig.actionFor(trigger),
            onSelectAction = { action -> onSetTriggerMapping(trigger, action) },
            onDismiss = { editingTrigger = null },
        )
    }
}

@Composable
fun DeleteProfileConfirmationDialog(
    profile: DeviceProfile,
    onConfirmDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = UecPalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceElevated,
        titleContentColor = palette.inkPrimary,
        textContentColor = palette.inkSecondary,
        title = { Text("Delete '${profile.displayName}'?") },
        text = {
            Text(
                "This deletes only this profile's mappings and observed capability history. " +
                    "Other profiles and the Default Fallback profile remain unaffected."
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirmDelete) {
                Text("Delete", color = palette.statusError, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.inkSecondary)
            }
        },
    )
}

@Composable
fun ProfileListCard(
    profile: DeviceProfile,
    capabilities: DeviceCapabilities,
    isActive: Boolean,
    onInspectDetails: () -> Unit,
    onActivate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = UecPalette.current
    val statuses = remember(profile.mappingConfig, capabilities) {
        capabilities.resolveStatuses(profile.mappingConfig)
    }
    val configuredCount = statuses.count { it.isConfigured }
    val detectedCount = statuses.count { it.isDetected }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onInspectDetails),
        shape = MaterialTheme.shapes.large,
        color = palette.surfaceElevated,
        border = BorderStroke(
            width = if (isActive) 1.5.dp else 1.dp,
            color = if (isActive) palette.accent.copy(alpha = 0.7f) else palette.hairline,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = UecSpacing.md, vertical = UecSpacing.sm),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = UecSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = profile.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.inkPrimary,
                    )
                    if (isActive) {
                        UecStatusBadge(label = "Active", tone = UecStatusTone.OPERATIONAL)
                    } else if (profile.isDefaultFallback) {
                        UecStatusBadge(label = "Fallback", tone = UecStatusTone.NEUTRAL)
                    }
                }
                Text(
                    text = profile.deviceIdentity?.displaySummary()
                        ?: if (profile.isDefaultFallback) "Fallback for unmatched / unknown devices" else "Unbound manual profile",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                )
                Text(
                    text = "$configuredCount configured • $detectedCount detected • " +
                        if (profile.mappingConfig.isEnabled) "Enabled" else "Paused",
                    style = UecMonoLabelStyle,
                    color = palette.inkTertiary,
                )
            }

            if (isActive) {
                OutlinedButton(onClick = onInspectDetails) {
                    Text("Details", style = MaterialTheme.typography.labelMedium)
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(UecSpacing.xxs)) {
                    TextButton(onClick = onActivate) {
                        Text("Activate", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

private fun buildDeviceBindingChoices(
    connected: List<DeviceIdentity>,
    bonded: List<DeviceIdentity>,
    currentSelection: DeviceIdentityReference?,
): List<ProfileDeviceChoice> {
    val choices = mutableListOf(
        ProfileDeviceChoice(
            label = "No device binding (manual profile)",
            subtitle = "Activate manually from the profile list",
            reference = null,
        )
    )
    val seenKeys = hashSetOf<String>()

    fun addIdentityIfUnique(ref: DeviceIdentityReference, sourceTag: String) {
        val dedupeKey = ref.stableKey ?: "name:${ref.normalizedLastKnownName ?: return}"
        if (!seenKeys.add(dedupeKey)) return
        choices += ProfileDeviceChoice(
            label = ref.lastKnownDeviceName ?: "Unnamed Device",
            subtitle = "$sourceTag • ${ref.displaySummary()}",
            reference = ref,
        )
    }

    currentSelection?.let { addIdentityIfUnique(it, "Current binding") }
    connected.filter { it.isIdentifiable }.forEach {
        addIdentityIfUnique(it.toReference(), "Connected (${it.transportType.label})")
    }
    bonded.filter { it.isIdentifiable }.forEach {
        addIdentityIfUnique(it.toReference(), "Paired (${it.transportType.label})")
    }
    return choices
}

private fun sameIdentityBinding(
    a: DeviceIdentityReference?,
    b: DeviceIdentityReference?,
): Boolean {
    if (a == null && b == null) return true
    if (a == null || b == null) return false
    if (a.stableKey != null || b.stableKey != null) {
        return a.stableKey == b.stableKey
    }
    return a.normalizedLastKnownName == b.normalizedLastKnownName
}

private val PROFILE_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)

private fun formatProfileTimestamp(epochMs: Long): String {
    if (epochMs <= 0L) return "—"
    return PROFILE_TIME_FORMATTER.format(
        Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault())
    )
}
