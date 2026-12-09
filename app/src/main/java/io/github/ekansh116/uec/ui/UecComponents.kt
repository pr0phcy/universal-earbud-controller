package io.github.ekansh116.uec.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ekansh116.uec.mapping.MappedActionType
import io.github.ekansh116.uec.mapping.NormalizedTrigger
import io.github.ekansh116.uec.profile.CapabilityClassification
import io.github.ekansh116.uec.profile.TriggerCapabilityStatus

enum class UecStatusTone {
    OPERATIONAL,
    ATTENTION,
    ERROR,
    NEUTRAL,
}

@Composable
private fun toneColors(tone: UecStatusTone): Pair<Color, Color> {
    val palette = UecPalette.current
    return when (tone) {
        UecStatusTone.OPERATIONAL -> palette.statusOk to palette.statusOkSurface
        UecStatusTone.ATTENTION -> palette.statusWarn to palette.statusWarnSurface
        UecStatusTone.ERROR -> palette.statusError to palette.statusErrorSurface
        UecStatusTone.NEUTRAL -> palette.statusNeutral to palette.statusNeutralSurface
    }
}

@Composable
fun UecStatusDot(
    tone: UecStatusTone,
    modifier: Modifier = Modifier,
) {
    val (foreground, _) = toneColors(tone)
    val animatedColor by animateColorAsState(
        targetValue = foreground,
        animationSpec = tween(durationMillis = 220),
        label = "statusDotColor",
    )
    Box(
        modifier = modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(animatedColor),
    )
}

@Composable
fun UecStatusBadge(
    label: String,
    tone: UecStatusTone,
    modifier: Modifier = Modifier,
) {
    val (foreground, background) = toneColors(tone)
    val animatedBg by animateColorAsState(background, tween(220), label = "badgeBg")
    val animatedFg by animateColorAsState(foreground, tween(220), label = "badgeFg")

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(animatedBg)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(animatedFg),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = animatedFg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun HairlineDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier,
        thickness = 1.dp,
        color = UecPalette.current.hairline,
    )
}

@Composable
fun EditorialSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = UecSpacing.xs, bottom = UecSpacing.xs),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = UecPalette.current.inkSecondary,
        )
        if (trailing != null) {
            trailing()
        }
    }
}

@Composable
fun EditorialContainer(
    modifier: Modifier = Modifier,
    subtleBackground: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = UecPalette.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = if (subtleBackground) palette.surfaceSubtle else palette.surfaceElevated,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        border = BorderStroke(1.dp, palette.hairline),
    ) {
        Column(content = content)
    }
}

@Composable
fun EditorialSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val palette = UecPalette.current
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = palette.onAccent,
            checkedTrackColor = palette.accent,
            uncheckedThumbColor = palette.inkSecondary,
            uncheckedTrackColor = palette.surfaceSubtle,
            uncheckedBorderColor = palette.hairlineStrong,
        ),
    )
}

@Composable
fun SpecKeyValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    isMonospace: Boolean = false,
    tone: UecStatusTone? = null,
) {
    val palette = UecPalette.current
    val valueColor = if (tone != null) toneColors(tone).first else palette.inkPrimary

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = UecSpacing.md, vertical = 11.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkSecondary,
            modifier = Modifier
                .weight(0.44f)
                .padding(end = UecSpacing.sm),
        )
        Text(
            text = value,
            style = if (isMonospace) UecMonoBodyStyle else MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
            color = valueColor,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(0.56f),
        )
    }
}

@Composable
fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = UecPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 60.dp)
            .clickable(role = Role.Switch) { onCheckedChange(!checked) }
            .padding(horizontal = UecSpacing.md, vertical = UecSpacing.sm),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = UecSpacing.md),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = palette.inkPrimary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkSecondary,
            )
        }
        EditorialSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
fun SettingsNavigationRow(
    title: String,
    subtitle: String,
    valueLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = UecPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clickable(onClick = onClick)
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
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = palette.inkPrimary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkSecondary,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.labelMedium,
                color = palette.inkPrimary,
            )
            UecIcons.ChevronRight(color = palette.inkTertiary)
        }
    }
}

@Composable
fun AttentionBanner(
    title: String,
    description: String,
    tone: UecStatusTone,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val (foreground, surfaceColor) = toneColors(tone)
    val palette = UecPalette.current

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = surfaceColor,
        border = BorderStroke(1.dp, foreground.copy(alpha = 0.28f)),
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
                    .padding(end = if (actionLabel != null) UecSpacing.sm else 0.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    UecStatusDot(tone = tone)
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.inkPrimary,
                    )
                }
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                )
            }
            if (actionLabel != null && onAction != null) {
                TextButton(onClick = onAction) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = foreground,
                    )
                }
            }
        }
    }
}

@Composable
fun MappingRowItem(
    trigger: NormalizedTrigger,
    selectedAction: MappedActionType,
    mappingEnabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    capabilityStatus: TriggerCapabilityStatus? = null,
) {
    val palette = UecPalette.current
    val isAssigned = selectedAction != MappedActionType.NONE
    val rowAlpha = if (mappingEnabled) 1f else 0.56f

    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 60.dp)
            .clickable(onClick = onClick)
            .alpha(rowAlpha)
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = triggerEditorialName(trigger),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = palette.inkPrimary,
                )
                capabilityStatus?.let { status ->
                    CapabilityStatusTag(status = status)
                }
            }
            Text(
                text = triggerEditorialHint(trigger),
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkSecondary,
            )
        }

        AnimatedContent(
            targetState = selectedAction,
            transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(120)) },
            label = "mappingActionTransition",
        ) { action ->
            Row(
                modifier = Modifier
                    .clip(MaterialTheme.shapes.small)
                    .background(if (isAssigned) palette.accentSoft else Color.Transparent)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (action != MappedActionType.NONE) {
                    UecIcons.DirectionGlyph(
                        directionLabel = action.label,
                        color = palette.accent,
                        size = 14.dp,
                    )
                }
                Text(
                    text = action.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isAssigned) palette.onAccentSoft else palette.inkTertiary,
                )
                UecIcons.ChevronRight(color = palette.inkTertiary, size = 14.dp)
            }
        }
    }
}

@Composable
fun CapabilityStatusTag(
    status: TriggerCapabilityStatus,
    modifier: Modifier = Modifier,
) {
    val palette = UecPalette.current
    val (label, fg, bg) = when (status.classification) {
        CapabilityClassification.DETECTED -> Triple(
            "Detected",
            palette.statusOk,
            palette.statusOkSurface,
        )
        CapabilityClassification.CONFIGURED -> Triple(
            "Configured",
            palette.statusWarn,
            palette.statusWarnSurface,
        )
        CapabilityClassification.UNKNOWN -> Triple(
            "Unknown",
            palette.statusNeutral,
            palette.statusNeutralSurface,
        )
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActionSelectorBottomSheet(
    trigger: NormalizedTrigger,
    currentAction: MappedActionType,
    onSelectAction: (MappedActionType) -> Unit,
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
                text = triggerEditorialName(trigger),
                style = MaterialTheme.typography.titleLarge,
                color = palette.inkPrimary,
            )
            Spacer(modifier = Modifier.height(UecSpacing.xxs))
            Text(
                text = "${triggerEditorialHint(trigger)} • Signal ${trigger.subtitle}",
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkSecondary,
            )
            Spacer(modifier = Modifier.height(UecSpacing.md))
            HairlineDivider()

            MappedActionType.entries.forEachIndexed { index, action ->
                val selected = action == currentAction
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 56.dp)
                        .clickable {
                            onSelectAction(action)
                            onDismiss()
                        }
                        .padding(vertical = UecSpacing.sm),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(UecSpacing.sm),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(MaterialTheme.shapes.small)
                                .background(if (selected) palette.accentSoft else palette.surfaceSubtle),
                            contentAlignment = Alignment.Center,
                        ) {
                            UecIcons.DirectionGlyph(
                                directionLabel = action.label,
                                color = if (selected) palette.accent else palette.inkSecondary,
                                size = 16.dp,
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = action.label,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = palette.inkPrimary,
                            )
                            Text(
                                text = actionDescription(action),
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkSecondary,
                            )
                        }
                    }
                    if (selected) {
                        UecIcons.CheckMark(color = palette.statusOk, size = 18.dp)
                    }
                }
                if (index < MappedActionType.entries.lastIndex) {
                    HairlineDivider()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemeSelectorBottomSheet(
    currentPreference: ThemePreference,
    onSelectPreference: (ThemePreference) -> Unit,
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
                text = "Appearance",
                style = MaterialTheme.typography.titleLarge,
                color = palette.inkPrimary,
            )
            Spacer(modifier = Modifier.height(UecSpacing.xxs))
            Text(
                text = "Choose how Universal Earbud Controller adapts its surface palette.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkSecondary,
            )
            Spacer(modifier = Modifier.height(UecSpacing.md))
            HairlineDivider()

            ThemePreference.entries.forEachIndexed { index, pref ->
                val selected = pref == currentPreference
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 56.dp)
                        .clickable {
                            onSelectPreference(pref)
                            onDismiss()
                        }
                        .padding(vertical = UecSpacing.sm),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = pref.label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = palette.inkPrimary,
                        )
                        Text(
                            text = pref.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary,
                        )
                    }
                    if (selected) {
                        UecIcons.CheckMark(color = palette.statusOk, size = 18.dp)
                    }
                }
                if (index < ThemePreference.entries.lastIndex) {
                    HairlineDivider()
                }
            }
        }
    }
}

@Composable
fun EmptyStatePanel(
    title: String,
    description: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = UecPalette.current
    EditorialContainer(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(UecSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(UecSpacing.xs),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = palette.inkPrimary,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkSecondary,
            )
            if (actionLabel != null && onAction != null) {
                Spacer(modifier = Modifier.height(UecSpacing.xxs))
                TextButton(onClick = onAction) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.inkPrimary,
                    )
                }
            }
        }
    }
}

@Composable
fun CollapsibleDiagnosticSection(
    title: String,
    summaryValue: String,
    tone: UecStatusTone,
    initiallyExpanded: Boolean = true,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = UecPalette.current
    var expanded by rememberSaveable(title) { mutableStateOf(initiallyExpanded) }

    EditorialContainer(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 52.dp)
                .clickable { expanded = !expanded }
                .padding(horizontal = UecSpacing.md, vertical = UecSpacing.sm),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f),
            ) {
                UecStatusDot(tone = tone)
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.inkPrimary,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = summaryValue,
                    style = UecMonoLabelStyle,
                    color = palette.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (expanded) "Hide" else "Show",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.inkTertiary,
                )
            }
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(180)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(150)) + fadeOut(tween(120)),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                HairlineDivider()
                content()
            }
        }
    }
}

fun triggerEditorialName(trigger: NormalizedTrigger): String = when (trigger) {
    NormalizedTrigger.NEXT -> "Next"
    NormalizedTrigger.PREVIOUS -> "Previous"
    NormalizedTrigger.PLAY_PAUSE -> "Play / Pause"
    NormalizedTrigger.PLAY_OR_PAUSE -> "Play or Pause"
}

fun triggerEditorialHint(trigger: NormalizedTrigger): String = when (trigger) {
    NormalizedTrigger.NEXT -> "Skip forward media button or gesture"
    NormalizedTrigger.PREVIOUS -> "Skip backward media button or gesture"
    NormalizedTrigger.PLAY_PAUSE -> "Combined toggle media button event"
    NormalizedTrigger.PLAY_OR_PAUSE -> "Separate Play / Pause state media keys"
}

fun actionDescription(action: MappedActionType): String = when (action) {
    MappedActionType.NONE -> "Ignore this earbud trigger"
    MappedActionType.SCROLL_DOWN -> "Scroll active window or feed downward"
    MappedActionType.SCROLL_UP -> "Scroll active window or feed upward"
    MappedActionType.SWIPE_LEFT -> "Perform horizontal left swipe gesture"
    MappedActionType.SWIPE_RIGHT -> "Perform horizontal right swipe gesture"
    MappedActionType.GLOBAL_BACK -> "Trigger system Back navigation action"
}
