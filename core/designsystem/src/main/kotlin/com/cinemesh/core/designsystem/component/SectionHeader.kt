package com.cinemesh.core.designsystem.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import com.cinemesh.core.designsystem.theme.CineMeshPreview
import com.cinemesh.core.designsystem.theme.CineMeshTheme
import com.cinemesh.core.designsystem.theme.Dimens
import com.cinemesh.core.designsystem.theme.Spacing

/**
 * The head of one block of a screen: a serif line, an optional plain-word line under it, and an
 * optional action pushed to the far edge.
 *
 * The action is set as tracked capitals rather than a button so a page of sections does not
 * become a page of buttons; it still owns a 48dp target.
 */
@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val palette = CineMeshTheme.colors
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = CineMeshTheme.typography.headlineSmall,
                color = palette.textPrimary,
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
        if (actionLabel != null && onAction != null) {
            val interaction = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .heightIn(min = Dimens.touchTarget)
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClick = onAction,
                    )
                    .padding(start = Spacing.sm),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Text(
                    text = actionLabel.uppercase(),
                    style = CineMeshTheme.typography.labelSmall,
                    color = palette.accent,
                )
            }
        }
    }
}

@Preview(name = "Section header")
@Composable
private fun SectionHeaderPreview() {
    CineMeshPreview {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.lg)) {
            SectionHeader(
                title = "Continue watching",
                supporting = "2 titles started on this phone",
            )
            SectionHeader(
                title = "Recently added",
                supporting = "12 titles across 3 phones",
                actionLabel = "See all",
                onAction = {},
            )
        }
    }
}
