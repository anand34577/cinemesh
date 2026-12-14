package com.cinemesh.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.runtime.getValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.cinemesh.core.designsystem.theme.CineMeshPreview
import com.cinemesh.core.designsystem.theme.CineMeshTheme
import com.cinemesh.core.designsystem.theme.Dimens
import com.cinemesh.core.designsystem.theme.Spacing

/**
 * The four tabs of requirements section 10. The app maps these to its own navigation; the design
 * system only agrees on the order and the words.
 */
enum class Tab(val label: String, val icon: ImageVector, val selectedIcon: ImageVector) {
    HOME("Home", Icons.Outlined.Home, Icons.Rounded.Home),
    LIBRARY("Library", Icons.Outlined.VideoLibrary, Icons.Rounded.VideoLibrary),
    TOGETHER("Together", Icons.Outlined.Groups, Icons.Rounded.Groups),
    DEVICES("Friends", Icons.Outlined.Devices, Icons.Rounded.Devices),
}

/**
 * The head of a screen: a small accent line, the title in heavy type, one plain sentence of context,
 * and Settings always in the same corner.
 */
@Composable
fun TopBar(
    title: String,
    modifier: Modifier = Modifier,
    eyebrow: String? = null,
    subtitle: String? = null,
    onSettings: (() -> Unit)? = null,
    settingsContentDescription: String = "Settings",
    trailing: (@Composable () -> Unit)? = null,
) {
    val palette = CineMeshTheme.colors
    val interaction = remember { MutableInteractionSource() }
    Column(modifier = modifier.fillMaxWidth().statusBarsPadding()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = Spacing.md + 4.dp, end = Spacing.sm, top = Spacing.md, bottom = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                if (eyebrow != null) {
                    Text(
                        text = eyebrow.uppercase(),
                        style = CineMeshTheme.typography.labelSmall,
                        color = palette.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(Spacing.xxs))
                }
                Text(
                    text = title,
                    style = CineMeshTheme.typography.headlineLarge,
                    color = palette.textPrimary,
                )
                if (subtitle != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = CineMeshTheme.typography.bodySmall,
                        color = palette.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            trailing?.invoke()
            if (onSettings != null) {
                Box(
                    modifier = Modifier
                        .padding(start = Spacing.xs)
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(palette.surfaceRaised)
                        .border(Dimens.hairline, palette.hairline, CircleShape)
                        .clickable(
                            interactionSource = interaction,
                            indication = null,
                            role = Role.Button,
                            onClick = onSettings,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = settingsContentDescription,
                        tint = palette.textSecondary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}

/**
 * Four destinations in a floating bar. The current one sits in a gradient pill with its label; the
 * others are icons with their labels underneath, so the bar is legible without being loud.
 */
@Composable
fun BottomNav(
    selected: Tab,
    onSelect: (Tab) -> Unit,
    modifier: Modifier = Modifier,
    badges: Map<Tab, Int> = emptyMap(),
) {
    val palette = CineMeshTheme.colors
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(palette.background)
            .navigationBarsPadding()
            .padding(horizontal = Spacing.md, vertical = Spacing.xs),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(Dimens.navHeight)
                .clip(RoundedCornerShape(50))
                .background(palette.surfaceRaised.copy(alpha = 0.97f))
                .border(Dimens.hairline, palette.hairline, RoundedCornerShape(50))
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Tab.entries.forEach { tab ->
                val isSelected = tab == selected
                val interaction = remember(tab) { MutableInteractionSource() }
                val weight by animateFloatAsState(if (isSelected) 1.5f else 1f, tween(220), label = "tab-weight")
                Box(
                    modifier = Modifier
                        .weight(weight)
                        .fillMaxHeight()
                        .padding(vertical = 7.dp, horizontal = 2.dp)
                        .clip(RoundedCornerShape(50))
                        .then(
                            if (isSelected) {
                                Modifier.background(palette.accent)
                            } else {
                                Modifier
                            },
                        )
                        .selectable(
                            selected = isSelected,
                            interactionSource = interaction,
                            indication = null,
                            role = Role.Tab,
                            onClick = { onSelect(tab) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box {
                            Icon(
                                imageVector = if (isSelected) tab.selectedIcon else tab.icon,
                                contentDescription = if (isSelected) null else tab.label,
                                tint = if (isSelected) palette.onAccent else palette.textTertiary,
                                modifier = Modifier.size(22.dp),
                            )
                            val count = badges[tab] ?: 0
                            if (count > 0 && !isSelected) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .offset(x = 5.dp, y = (-3).dp)
                                        .size(9.dp)
                                        .clip(CircleShape)
                                        .background(palette.accent)
                                        .border(1.5.dp, palette.surfaceRaised, CircleShape),
                                )
                            }
                        }
                        AnimatedVisibility(visible = isSelected) {
                            Text(
                                text = tab.label,
                                style = CineMeshTheme.typography.labelLarge,
                                color = palette.onAccent,
                                maxLines = 1,
                                modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Preview(name = "Top bar and bottom nav", widthDp = 400)
@Composable
private fun NavigationPreview() {
    CineMeshPreview(pagePadding = 0.dp) {
        Column {
            TopBar(
                title = "Library",
                eyebrow = "CineMesh",
                subtitle = "12 titles across 3 phones",
                onSettings = {},
            )
            Spacer(Modifier.height(Spacing.lg))
            BottomNav(selected = Tab.LIBRARY, onSelect = {})
        }
    }
}

@Preview(name = "Bottom nav, light", widthDp = 400)
@Composable
private fun BottomNavLightPreview() {
    CineMeshPreview(pagePadding = 0.dp, darkTheme = false) {
        BottomNav(selected = Tab.HOME, onSelect = {})
    }
}
