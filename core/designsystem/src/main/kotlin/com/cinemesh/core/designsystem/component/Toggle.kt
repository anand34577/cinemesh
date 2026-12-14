package com.cinemesh.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.cinemesh.core.designsystem.theme.CineMeshPreview
import com.cinemesh.core.designsystem.theme.CineMeshTheme
import com.cinemesh.core.designsystem.theme.Dimens
import com.cinemesh.core.designsystem.theme.Spacing

/**
 * One thing that is on or off, with the sentence that explains what it means.
 *
 * The whole row is the target, not the switch: a thumb aiming at a 52×32dp control on a 6-inch
 * phone misses it often enough to matter, so the row carries [Role.Switch] and the switch itself is
 * decorative. That also gives a screen reader one stop per setting instead of two.
 *
 * [supporting] is not optional decoration — every switch in this app changes what another person can
 * see, and "Shared with your group" alone does not say what happens to the file.
 */
@Composable
fun ToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
) {
    val palette = CineMeshTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.touchTarget)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = CineMeshTheme.typography.titleSmall,
                color = if (enabled) palette.textPrimary else palette.textTertiary,
            )
            if (supporting != null) {
                Text(
                    text = supporting,
                    style = CineMeshTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    modifier = Modifier.padding(top = Spacing.xxs),
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = palette.onAccent,
                checkedTrackColor = palette.accent,
                checkedBorderColor = palette.accent,
                uncheckedThumbColor = palette.textTertiary,
                uncheckedTrackColor = palette.surfaceRaised,
                uncheckedBorderColor = palette.hairline,
                disabledCheckedTrackColor = palette.accentQuiet,
                disabledUncheckedTrackColor = palette.surfaceRaised,
            ),
        )
    }
}

@Preview(name = "Toggle rows")
@Composable
private fun ToggleRowPreview() {
    CineMeshPreview {
        Column(modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.md)) {
            ToggleRow(
                label = "Shared with your group",
                checked = true,
                onCheckedChange = {},
                supporting = "Anyone in the group can find this title and play it from this phone.",
            )
            ToggleRow(
                label = "Shared with your group",
                checked = false,
                onCheckedChange = {},
                supporting = "Hidden titles stay on this phone and never appear in anyone else's library.",
            )
            ToggleRow(
                label = "Nobody can see this yet",
                checked = false,
                onCheckedChange = {},
                enabled = false,
                supporting = "Start or join a group first.",
            )
            Spacer(Modifier.height(Spacing.md))
        }
    }
}
