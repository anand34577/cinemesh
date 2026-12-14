package com.cinemesh.core.designsystem.component

import androidx.compose.ui.draw.clip
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.cinemesh.core.designsystem.format.CineMeshFormat
import com.cinemesh.core.designsystem.theme.CineMeshPreview
import com.cinemesh.core.designsystem.theme.CineMeshTheme
import com.cinemesh.core.designsystem.theme.Dimens
import com.cinemesh.core.designsystem.theme.Motion
import com.cinemesh.core.designsystem.theme.Spacing
import com.cinemesh.core.designsystem.theme.Tone

/** One row in a sheet. [description] is the second line: why this row exists, in plain words. */
data class SheetAction(
    val label: String,
    val onClick: () -> Unit,
    val tone: ActionTone = ActionTone.SECONDARY,
    val description: String? = null,
    val icon: ImageVector? = null,
    val enabled: Boolean = true,
)

/**
 * A sheet's body, without any of the window or animation plumbing, so it can be previewed and
 * reused. Destructive rows are red text, never a red paragraph: the sentence above the row is
 * what explains the consequence.
 *
 * @param body free-form content between the header and the actions: the list of phones a title
 *   lives on, or the detail of what stopping sharing will interrupt.
 */
@Composable
fun ActionSheetContent(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    body: (@Composable ColumnScope.() -> Unit)? = null,
    actions: List<SheetAction> = emptyList(),
    cancelLabel: String? = "Cancel",
    /** The title's frame, when this phone has one: a sheet that names a film should show it. */
    posterPath: String? = null,
    posterKey: String = title,
) {
    val palette = CineMeshTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = Dimens.sheetMaxWidth)
            .statusBarsPadding()
            .padding(top = Spacing.xl)
            .background(
                color = palette.surface,
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            )
            // A long episode list or a landscape phone must scroll, not clip the actions away.
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = Spacing.md)
            .padding(top = Spacing.sm, bottom = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .width(Spacing.xl)
                .height(3.dp)
                .background(palette.hairline, RoundedCornerShape(2.dp)),
        )
        PosterBackdrop(
            posterKey = posterKey,
            posterPath = posterPath,
            scrimStrength = 0.45f,
            modifier = Modifier
                .fillMaxWidth()
                .height(Dimens.sheetHeroHeight)
                .clip(RoundedCornerShape(20.dp)),
        ) {}
        Spacer(Modifier.height(Spacing.xs))
        Text(
            text = title,
            style = CineMeshTheme.typography.headlineSmall,
            color = palette.textPrimary,
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = CineMeshTheme.typography.bodySmall,
                color = palette.textSecondary,
            )
        }
        if (body != null) {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) { body() }
        }
        if (actions.isNotEmpty()) {
            Spacer(Modifier.height(Spacing.xs))
            Hairline()
            actions.forEach { action -> SheetActionRow(action = action) }
        }
        if (cancelLabel != null) {
            Spacer(Modifier.height(Spacing.xxs))
            ActionButton(
                label = cancelLabel,
                onClick = onDismiss,
                tone = ActionTone.QUIET,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SheetActionRow(action: SheetAction) {
    val palette = CineMeshTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val contentColor = when (action.tone) {
        ActionTone.DESTRUCTIVE -> palette.alert
        ActionTone.PRIMARY -> palette.accent
        else -> palette.textPrimary
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (action.enabled) 1f else 0.45f)
            .heightIn(min = Dimens.touchTarget)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = action.enabled,
                role = Role.Button,
                onClick = action.onClick,
            )
            .padding(vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        if (action.icon != null) {
            Icon(
                imageVector = action.icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(18.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = action.label,
                style = CineMeshTheme.typography.titleSmall,
                color = contentColor,
            )
            if (action.description != null) {
                Text(
                    text = action.description,
                    style = CineMeshTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
        }
    }
}

/**
 * A modal sheet. It is a real modal - back and outside taps dismiss, focus stays inside - with a
 * short slide of its own instead of Material's spring, because nothing in this app bounces.
 */
@Composable
fun ActionSheet(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    body: (@Composable ColumnScope.() -> Unit)? = null,
    actions: List<SheetAction> = emptyList(),
    cancelLabel: String? = "Cancel",
    posterPath: String? = null,
    posterKey: String = title,
) {
    val palette = CineMeshTheme.colors
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
            usePlatformDefaultWidth = false,
        ),
    ) {
        var visible by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { visible = true }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.scrim)
                .pointerInput(Unit) { detectTapGestures { onDismiss() } },
            contentAlignment = Alignment.BottomCenter,
        ) {
            AnimatedVisibility(
                visible = visible,
                enter = slideInVertically(animationSpec = tween(Motion.transitionMs)) { height -> height } +
                    fadeIn(animationSpec = tween(Motion.transitionMs)),
                exit = slideOutVertically(animationSpec = tween(Motion.transitionMs)) { height -> height } +
                    fadeOut(animationSpec = tween(Motion.transitionMs)),
                modifier = modifier,
            ) {
                Box(
                    // Swallows taps so a tap on the sheet itself is not read as "outside".
                    modifier = Modifier.pointerInput(Unit) { detectTapGestures { } },
                ) {
                    ActionSheetContent(
                        title = title,
                        onDismiss = onDismiss,
                        subtitle = subtitle,
                        body = body,
                        actions = actions,
                        cancelLabel = cancelLabel,
                        posterPath = posterPath,
                        posterKey = posterKey,
                    )
                }
            }
        }
    }
}

/**
 * One phone a title can be played from, as the library sheet lists them: name, whether it is
 * reachable right now, and whether it is the phone you are holding.
 */
@Composable
fun SourceRow(
    deviceName: String,
    online: Boolean,
    isSelf: Boolean,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val palette = CineMeshTheme.colors
    val interaction = remember { MutableInteractionSource() }
    // The row already names this phone, so a status that says so again ("This phone · on this
    // phone") is noise: the accent dot carries "ready", and a peer's row needs the word because its
    // name does not promise the bytes.
    val status = when {
        !online -> "offline"
        isSelf -> ""
        else -> "available"
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.touchTarget)
            .semantics(mergeDescendants = true) { }
            .then(
                if (onClick == null) {
                    Modifier
                } else {
                    Modifier.clickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClick = onClick,
                    )
                },
            )
            .padding(vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        StatusDot(tone = if (online) Tone.ACCENT else Tone.ALERT)
        Text(
            text = deviceName,
            style = CineMeshTheme.typography.bodyMedium,
            color = palette.textPrimary,
            modifier = Modifier.weight(1f),
        )
        if (status.isNotEmpty()) Text(
            text = status,
            style = CineMeshTheme.typography.labelLarge,
            color = if (online) palette.textSecondary else palette.alert,
        )
    }
}

@Preview(name = "Action sheet")
@Composable
private fun ActionSheetPreview() {
    CineMeshPreview(pagePadding = 0.dp) {
        ActionSheetContent(
            title = "Halcyon Drift",
            subtitle = "2023 · 2h 4m · 18 GB",
            onDismiss = {},
            body = {
                SourceRow(deviceName = "Mira's Pixel", online = true, isSelf = false)
                SourceRow(deviceName = "This phone", online = true, isSelf = true)
                SourceRow(deviceName = "Jonah's S22", online = false, isSelf = false)
            },
            actions = listOf(
                SheetAction(label = "Play here", onClick = {}, tone = ActionTone.PRIMARY, description = "Starts on this phone"),
                SheetAction(label = "Watch together", onClick = {}, description = "Opens a room and invites the group"),
                SheetAction(label = "Forget my place", onClick = {}, tone = ActionTone.DESTRUCTIVE, description = "Clears the resume point at " + CineMeshFormat.clock(41L * 60_000L)),
            ),
        )
    }
}

@Preview(name = "Source row")
@Composable
private fun SourceRowPreview() {
    CineMeshPreview(darkTheme = false) {
        Column {
            SourceRow(deviceName = "Mira's Pixel", online = true, isSelf = false)
            SourceRow(deviceName = "This phone", online = true, isSelf = true)
            SourceRow(deviceName = "Jonah's S22", online = false, isSelf = false)
        }
    }
}
