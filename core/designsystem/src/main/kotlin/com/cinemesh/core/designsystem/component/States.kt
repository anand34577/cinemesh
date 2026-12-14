package com.cinemesh.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons

import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.cinemesh.core.designsystem.theme.CineMeshPreview
import com.cinemesh.core.designsystem.theme.CineMeshTheme
import com.cinemesh.core.designsystem.theme.Dimens
import com.cinemesh.core.designsystem.theme.Spacing


/**
 * Nothing here yet, and here is what to do about it.
 *
 * The body is required, not optional: every empty state in this app has to name the next step in
 * plain words, which is the rule from requirements section 10 that gets forgotten first.
 */
@Composable
fun EmptyState(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    icon: ImageVector? = null,
) {
    val palette = CineMeshTheme.colors
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Box(
            modifier = Modifier
                .width(Spacing.lg)
                .height(Dimens.hairline)
                .background(palette.accent.copy(alpha = 0.6f)),
        )
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.textTertiary,
                modifier = Modifier.padding(top = Spacing.xs),
            )
        }
        Text(
            text = title,
            style = CineMeshTheme.typography.headlineMedium,
            color = palette.textPrimary,
        )
        Text(
            text = body,
            style = CineMeshTheme.typography.bodyMedium,
            color = palette.textSecondary,
        )
        if (actionLabel != null && onAction != null) {
            ActionButton(
                label = actionLabel,
                onClick = onAction,
                tone = ActionTone.PRIMARY,
                modifier = Modifier.padding(top = Spacing.xs),
            )
        }
    }
}

/**
 * Something failed. One plain sentence, and a control that does the next useful thing.
 *
 * Offline and permission-denied are failures of this shape: they pass their own notice sentence
 * and their own next step ("Open Devices", "Allow near-by devices") rather than a different
 * component, so there is exactly one place where an error is allowed to look like an error.
 */
@Composable
fun ErrorState(
    message: String,
    nextStepLabel: String,
    onNextStep: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = "That didn't work",
    detail: String? = null,
    icon: ImageVector = Icons.Filled.Warning,
) {
    val palette = CineMeshTheme.colors
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.alert,
                modifier = Modifier.size(Spacing.md),
            )
            Text(
                text = title,
                style = CineMeshTheme.typography.headlineSmall,
                color = palette.textPrimary,
            )
        }
        Text(
            text = message,
            style = CineMeshTheme.typography.bodyMedium,
            color = palette.textSecondary,
        )
        if (detail != null) {
            Text(
                text = detail,
                style = CineMeshTheme.typography.bodySmall,
                color = palette.textTertiary,
            )
        }
        ActionButton(
            label = nextStepLabel,
            onClick = onNextStep,
            tone = ActionTone.PRIMARY,
            modifier = Modifier.padding(top = Spacing.xs),
        )
    }
}

/**
 * Loading without a spinner: still poster-shaped blocks and one sentence about what is being
 * looked for. A looping animation on a screen that may sit still for two seconds reads as a
 * stutter, and there is no shimmer in this design language.
 */
@Composable
fun LoadingState(
    message: String,
    modifier: Modifier = Modifier,
    placeholderCount: Int = 3,
) {
    val palette = CineMeshTheme.colors
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            repeat(placeholderCount) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .aspectRatio(Dimens.posterAspect)
                        .background(palette.surfaceRaised, MaterialTheme.shapes.small),
                )
            }
        }
        Text(
            text = message,
            style = CineMeshTheme.typography.bodyMedium,
            color = palette.textSecondary,
        )
    }
}

@Preview(name = "Empty state, dark")
@Composable
private fun EmptyStatePreview() {
    CineMeshPreview {
        EmptyState(
            title = "No titles yet",
            body = "Nobody in Living room has shared a folder this phone can see. " +
                "Ask a friend to turn on sharing, then pull down to look again.",
            actionLabel = "Open Devices",
            onAction = {},
            icon = Icons.Filled.Info,
        )
    }
}

@Preview(name = "Empty state, filtered")
@Composable
private fun EmptyStateFilteredPreview() {
    CineMeshPreview(darkTheme = false) {
        EmptyState(
            title = "Nothing matches that",
            body = "12 titles are in the library, but none of them are movies from this phone. " +
                "Clear the filters to see everything again.",
            actionLabel = "Clear filters",
            onAction = {},
        )
    }
}

@Preview(name = "Error state")
@Composable
private fun ErrorStatePreview() {
    CineMeshPreview {
        ErrorState(
            message = "This phone can't see the local network, so it can't find your friends' phones.",
            detail = "Near-by devices is turned off for CineMesh.",
            nextStepLabel = "Open Devices",
            onNextStep = {},
        )
    }
}

@Preview(name = "Loading state")
@Composable
private fun LoadingStatePreview() {
    CineMeshPreview {
        LoadingState(message = "Looking for titles on this Wi-Fi…")
    }
}
