package com.cinemesh.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.cinemesh.core.designsystem.theme.CineMeshPreview
import com.cinemesh.core.designsystem.theme.CineMeshTheme
import com.cinemesh.core.designsystem.theme.Dimens
import com.cinemesh.core.designsystem.theme.Spacing
import com.cinemesh.core.designsystem.theme.Tone

/**
 * Search. A hairline box rather than a filled field, so it sits on the page instead of on top of
 * it. The magnifier is decorative; the field itself carries the spoken label.
 */
@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Search titles",
    contentDescription: String = "Search the library",
    onClear: (() -> Unit)? = null,
) {
    val palette = CineMeshTheme.colors
    val shape = MaterialTheme.shapes.small
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.touchTarget)
            .background(palette.surface, shape)
            .border(Dimens.hairline, palette.hairline, shape)
            .padding(horizontal = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        Icon(
            imageVector = Icons.Filled.Search,
            contentDescription = null,
            tint = palette.textTertiary,
            modifier = Modifier.size(18.dp),
        )
        Box(modifier = Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = CineMeshTheme.typography.bodyMedium,
                    color = palette.textTertiary,
                    maxLines = 1,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { this.contentDescription = contentDescription },
                textStyle = CineMeshTheme.typography.bodyMedium.copy(color = palette.textPrimary),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                interactionSource = interaction,
                cursorBrush = SolidColor(palette.accent),
            )
        }
        if (value.isNotEmpty() && onClear != null) {
            Box(
                modifier = Modifier
                    .size(Dimens.touchTarget)
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClickLabel = "Clear the search",
                        onClick = onClear,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Clear the search",
                    tint = palette.textSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/** One choice in a [FilterChips] row. Keys are the caller's, labels are what a person reads. */
@Immutable
data class FilterOption(val key: String, val label: String)

/**
 * A single-select row of filter chips. One choice at a time, because the library is either
 * "Movies" or "Series" and never both; the row scrolls instead of squeezing labels.
 */
@Composable
fun FilterChips(
    options: List<FilterOption>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        contentPadding = contentPadding,
    ) {
        items(items = options, key = { option -> option.key }) { option ->
            FilterChip(
                label = option.label,
                selected = option.key == selectedKey,
                onClick = { onSelect(option.key) },
            )
        }
    }
}

@Composable
private fun FilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val palette = CineMeshTheme.colors
    val shape = RoundedCornerShape(Spacing.xxs)
    val interaction = remember { MutableInteractionSource() }
    val fill = if (selected) palette.accentQuiet else androidx.compose.ui.graphics.Color.Transparent
    val edge = if (selected) palette.accent.copy(alpha = 0.55f) else palette.hairline
    val textColor = if (selected) palette.accent else palette.textSecondary

    Box(
        modifier = Modifier
            .heightIn(min = Dimens.touchTarget)
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .clip(shape)
                .background(fill)
                .border(Dimens.hairline, edge, shape)
                .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        ) {
            Text(
                text = label,
                style = CineMeshTheme.typography.labelLarge,
                color = textColor,
                maxLines = 1,
            )
        }
    }
}

@Preview(name = "Search and filters")
@Composable
private fun InputsPreview() {
    CineMeshPreview {
        androidx.compose.foundation.layout.Column(
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            SearchField(value = "", onValueChange = {})
            SearchField(value = "nightfall", onValueChange = {}, onClear = {})
            FilterChips(
                options = listOf(
                    FilterOption("ALL", "All"),
                    FilterOption("MOVIES", "Movies"),
                    FilterOption("SERIES", "Series"),
                    FilterOption("MINE", "Mine"),
                    FilterOption("AVAILABLE", "Available"),
                ),
                selectedKey = "MOVIES",
                onSelect = {},
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Pill(label = "Joined", tone = Tone.ACCENT)
                Pill(label = "Solo", tone = Tone.QUIET)
            }
        }
    }
}
