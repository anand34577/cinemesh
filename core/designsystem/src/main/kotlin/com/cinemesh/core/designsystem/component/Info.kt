package com.cinemesh.core.designsystem.component

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.cinemesh.core.designsystem.theme.CineMeshPreview
import com.cinemesh.core.designsystem.theme.CineMeshTheme
import com.cinemesh.core.designsystem.theme.Dimens
import com.cinemesh.core.designsystem.theme.Motion
import com.cinemesh.core.designsystem.theme.Spacing
import com.cinemesh.core.designsystem.theme.contentColor
import com.cinemesh.core.designsystem.theme.Tone

/** The 1dp rule that separates blocks. Used instead of boxes so its colour is never guessed. */
@Composable
fun Hairline(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(Dimens.hairline)
            .background(CineMeshTheme.colors.hairline),
    )
}

/**
 * One key and one value on a line: "Shared folders / 2", "Stops at / 15% battery".
 *
 * Settings and panels are almost entirely this shape, so it exists once and every panel lines up
 * with every other panel.
 */
@Composable
fun MetaRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueEmphasis: Boolean = false,
    valueTone: Tone? = null,
) {
    val palette = CineMeshTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = Spacing.xxs),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        Text(
            text = label,
            style = CineMeshTheme.typography.bodyMedium,
            color = palette.textSecondary,
            // A label is a label. It used to take the row's spare weight while the value was
            // measured first at full width, which squeezed short labels like "The source" onto two
            // lines. The value now takes the weight and wraps; the label stays on one line.
            maxLines = 1,
        )
        Text(
            text = value,
            modifier = Modifier.weight(1f),
            style = if (valueEmphasis) {
                CineMeshTheme.typography.titleSmall
            } else {
                CineMeshTheme.typography.bodyMedium
            },
            color = valueTone?.contentColor()
                ?: if (valueEmphasis) palette.textPrimary else palette.textSecondary,
            textAlign = TextAlign.End,
        )
    }
}

/**
 * A quiet box for a group of related facts: the sharing panel, the active-rooms card, the source
 * list inside a sheet. A hairline edge, no shadow, no fill that fights the page.
 */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = CineMeshTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                palette.surfaceRaised,
                MaterialTheme.shapes.large,
            )
            .border(Dimens.hairline, palette.hairline.copy(alpha = 0.7f), MaterialTheme.shapes.large)
            .padding(Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        content = content,
    )
}

/** What a control is for. Kept apart from [Tone] because a button's job is not a label's job. */
enum class ActionTone { PRIMARY, SECONDARY, DESTRUCTIVE, QUIET }

/**
 * The one button in the app. Text is never wrapped mid-phrase and the target is never smaller
 * than 48dp; [prominent] buys the 56dp height a screen's single main action deserves.
 */
@Composable
fun ActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tone: ActionTone = ActionTone.PRIMARY,
    enabled: Boolean = true,
    prominent: Boolean = false,
) {
    val palette = CineMeshTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) Motion.pressScale else 1f,
        animationSpec = tween(durationMillis = Motion.pressMs, easing = FastOutSlowInEasing),
        label = "button-press",
    )
    val fill = when (tone) {
        ActionTone.PRIMARY -> palette.accent
        ActionTone.SECONDARY -> palette.surfaceRaised
        ActionTone.DESTRUCTIVE -> palette.alertQuiet
        ActionTone.QUIET -> androidx.compose.ui.graphics.Color.Transparent
    }
    val textColor = when (tone) {
        ActionTone.PRIMARY -> palette.onAccent
        ActionTone.SECONDARY -> palette.textPrimary
        ActionTone.DESTRUCTIVE -> palette.alert
        ActionTone.QUIET -> palette.accent
    }
    val edge = when (tone) {
        ActionTone.PRIMARY -> androidx.compose.ui.graphics.Color.Transparent
        ActionTone.SECONDARY -> palette.hairline
        ActionTone.DESTRUCTIVE -> palette.alert.copy(alpha = 0.5f)
        ActionTone.QUIET -> androidx.compose.ui.graphics.Color.Transparent
    }
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(50)
    val brush = androidx.compose.ui.graphics.SolidColor(fill)

    Box(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.45f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .heightIn(min = if (prominent) 56.dp else Dimens.touchTarget)
            .background(brush, shape)
            .border(Dimens.hairline, edge, shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = if (prominent) Spacing.lg else Spacing.md),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = if (prominent) {
                CineMeshTheme.typography.titleMedium
            } else {
                CineMeshTheme.typography.labelLarge
            },
            color = textColor,
            maxLines = 1,
            textAlign = TextAlign.Center,
        )
    }
}

@Preview(name = "Meta rows")
@Composable
private fun MetaRowPreview() {
    CineMeshPreview {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            MetaRow(label = "Shared folders", value = "2", valueEmphasis = true)
            MetaRow(label = "Streams playing", value = "2 of 4", valueEmphasis = true)
            MetaRow(label = "Upload", value = "16.4 Mbps")
            MetaRow(label = "Stops sharing at", value = "15% battery")
            MetaRow(label = "This phone's battery", value = "11%", valueTone = Tone.ALERT)
        }
    }
}

@Preview(name = "Buttons and rows")
@Composable
private fun ActionsPreview() {
    CineMeshPreview {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            ActionButton(label = "Start a group", onClick = {}, prominent = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                ActionButton(label = "Play here", onClick = {})
                ActionButton(label = "Watch together", onClick = {}, tone = ActionTone.SECONDARY)
            }
            ActionButton(label = "Stop sharing", onClick = {}, tone = ActionTone.DESTRUCTIVE)
            ActionButton(label = "Clear filters", onClick = {}, tone = ActionTone.QUIET)
            Hairline()
            Panel {
                MetaRow(label = "Shared folders", value = "2", valueEmphasis = true)
                MetaRow(label = "Streams playing", value = "2", valueEmphasis = true)
                MetaRow(label = "Upload", value = "16.4 Mbps")
                MetaRow(label = "Stops sharing at", value = "15% battery")
            }
        }
    }
}
