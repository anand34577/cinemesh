package com.cinemesh.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cinemesh.core.designsystem.format.CineMeshFormat
import com.cinemesh.core.designsystem.theme.CineMeshPreview
import com.cinemesh.core.designsystem.theme.CineMeshTheme
import com.cinemesh.core.designsystem.theme.Dimens
import com.cinemesh.core.designsystem.theme.Spacing
import com.cinemesh.core.designsystem.theme.Tone
import com.cinemesh.core.designsystem.theme.borderColor
import com.cinemesh.core.designsystem.theme.containerColor
import com.cinemesh.core.designsystem.theme.contentColor

/**
 * A single coloured dot: online, offline, joined, stopping. It is decorative unless a caller gives
 * it a [contentDescription], so a dot that merely repeats the neighbouring word stays quiet for a
 * screen reader.
 */
@Composable
fun StatusDot(
    tone: Tone,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    dotSize: Dp = Dimens.dotSize,
) {
    val described = if (contentDescription == null) {
        modifier
    } else {
        modifier.semantics { this.contentDescription = contentDescription }
    }
    Box(
        modifier = described
            .size(dotSize)
            .clip(CircleShape)
            .background(tone.contentColor()),
    )
}

/** A dot and a word, for a row that has room for both. */
@Composable
fun StatusDot(
    tone: Tone,
    label: String,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    Row(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription?.let { spoken -> this.contentDescription = spoken }
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        StatusDot(tone = tone)
        Text(
            text = label,
            style = CineMeshTheme.typography.labelLarge,
            color = tone.contentColor(),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * A small tracked label carrying a tone. Used for state that is true right now: "Joined",
 * "Offline", "4K". When [onClick] is given it becomes a control and grows a full 48dp target
 * without drawing a bigger label.
 */
@Composable
fun Pill(
    label: String,
    modifier: Modifier = Modifier,
    tone: Tone = Tone.NEUTRAL,
    onClick: (() -> Unit)? = null,
    contentDescription: String? = null,
) {
    val shape = RoundedCornerShape(Spacing.xxs)
    val background = tone.containerColor()
    val interaction = remember { MutableInteractionSource() }

    if (onClick == null) {
        Box(modifier = modifier) {
            PillLabel(label = label, tone = tone, shape = shape, background = background)
        }
    } else {
        Box(
            modifier = modifier
                .heightIn(min = Dimens.touchTarget)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                )
                .semantics(mergeDescendants = true) {
                    contentDescription?.let { this.contentDescription = it }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            PillLabel(label = label, tone = tone, shape = shape, background = background)
        }
    }
}

@Composable
private fun PillLabel(
    label: String,
    tone: Tone,
    shape: RoundedCornerShape,
    background: Color,
) {
    Box(
        modifier = Modifier
            .clip(shape)
            .background(background)
            .border(Dimens.hairline, tone.borderColor(), shape)
            .padding(horizontal = Spacing.xs, vertical = Spacing.xxs),
    ) {
        Text(
            text = label.uppercase(),
            style = CineMeshTheme.typography.labelSmall,
            color = tone.contentColor(),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * How far into a title somebody is: three dp of accent along the bottom edge of a poster. Enough
 * to see across a room, quiet enough not to become furniture.
 */
@Composable
fun ResumeBar(
    fraction: Float,
    modifier: Modifier = Modifier,
    trackColor: Color = CineMeshTheme.colors.hairline,
    fillColor: Color = CineMeshTheme.colors.accent,
    contentDescription: String? = null,
) {
    val clamped = fraction.coerceIn(0f, 1f)
    val described = if (contentDescription == null) {
        modifier
    } else {
        modifier.semantics { this.contentDescription = contentDescription }
    }
    Box(
        modifier = described
            .fillMaxWidth()
            .height(Dimens.resumeBarHeight)
            .background(trackColor),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(clamped)
                .fillMaxHeight()
                .background(fillColor),
        )
    }
}

/**
 * The always-on strip that says other people can stream from this phone right now (requirements
 * section 10). It belongs on every screen while sharing is on: "am I uploading to somebody's
 * phone" is not a question a person should have to go and look up.
 */
@Composable
fun SharingIndicator(
    folderCount: Int,
    activeStreams: Int,
    modifier: Modifier = Modifier,
    uploadingKbps: Int? = null,
    onClick: (() -> Unit)? = null,
) {
    val palette = CineMeshTheme.colors
    val folders = if (folderCount == 1) "1 folder" else "$folderCount folders"
    val streams = when (activeStreams) {
        0 -> "nobody watching"
        1 -> "1 stream playing"
        else -> "$activeStreams streams playing"
    }
    val spoken = if (activeStreams == 0) {
        "Sharing $folders. Nobody is streaming right now."
    } else {
        "Sharing $folders. $activeStreams streams playing."
    }
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(palette.accentQuiet)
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
            .semantics(mergeDescendants = true) { contentDescription = spoken }
            .padding(horizontal = Spacing.md, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        StatusDot(tone = Tone.ACCENT)
        Text(
            text = "Sharing $folders",
            style = CineMeshTheme.typography.labelLarge,
            color = palette.accent,
            maxLines = 1,
        )
        Text(
            text = "·",
            style = CineMeshTheme.typography.labelLarge,
            color = palette.accent.copy(alpha = 0.6f),
        )
        Text(
            text = streams,
            style = CineMeshTheme.typography.labelLarge,
            color = palette.accent.copy(alpha = 0.85f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (uploadingKbps != null && uploadingKbps > 0) {
            Text(
                text = "${CineMeshFormat.rate(uploadingKbps)} up",
                style = CineMeshTheme.typography.labelMedium,
                color = palette.accent.copy(alpha = 0.7f),
                maxLines = 1,
            )
        }
    }
}

@Preview(name = "Indicators, dark")
@Composable
private fun IndicatorsPreview() {
    CineMeshPreview {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                StatusDot(tone = Tone.ACCENT, label = "Available")
                StatusDot(tone = Tone.ALERT, label = "Offline")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Pill(label = "Joined", tone = Tone.ACCENT)
                Pill(label = "4K", tone = Tone.NEUTRAL)
                Pill(label = "Solo", tone = Tone.QUIET)
            }
            ResumeBar(fraction = 0.42f, modifier = Modifier.widthIn(max = 220.dp))
            SharingIndicator(folderCount = 2, activeStreams = 2, uploadingKbps = 16_400)
        }
    }
}

@Preview(name = "Indicators, light")
@Composable
private fun IndicatorsLightPreview() {
    CineMeshPreview(darkTheme = false) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                StatusDot(tone = Tone.ACCENT, label = "Available")
                StatusDot(tone = Tone.ALERT, label = "Offline")
            }
            SharingIndicator(folderCount = 1, activeStreams = 0)
        }
    }
}
