package com.cinemesh.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.cinemesh.app.BuildConfig
import com.cinemesh.app.CineMeshApplication
import com.cinemesh.core.designsystem.component.ActionButton
import com.cinemesh.core.designsystem.component.ActionTone
import com.cinemesh.core.designsystem.component.BottomNav
import com.cinemesh.core.designsystem.component.Panel
import com.cinemesh.core.designsystem.component.SectionHeader
import com.cinemesh.core.designsystem.component.Tab
import com.cinemesh.core.designsystem.component.TopBar
import com.cinemesh.core.designsystem.theme.CineMeshTheme
import com.cinemesh.core.designsystem.theme.Spacing
import com.cinemesh.core.model.Cinemesh

/** What you share, what you're called, and what this app promises about your privacy. */
@Composable
internal fun SettingsScreen(
    container: CineMeshApplication.Container,
    onAddFolder: () -> Unit,
    onBack: () -> Unit,
    onTabSelected: (Tab) -> Unit,
    announce: (String) -> Unit,
) {
    val palette = CineMeshTheme.colors
    var name by remember { mutableStateOf(container.identity.displayName) }
    BackHandler(onBack = onBack)

    Column(Modifier.fillMaxSize().background(palette.background)) {
        TopBar(title = "Settings", eyebrow = "CineMesh", subtitle = "Your name, your folders, your privacy.")
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = Spacing.md, end = Spacing.md, bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            item { SectionHeader(title = "This phone", supporting = "How friends see you") }
            item {
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Avatar(name, 48.dp)
                        Spacer(Modifier.width(Spacing.md))
                        Column(Modifier.weight(1f)) {
                            Text(container.identity.displayName, style = CineMeshTheme.typography.titleLarge, color = palette.textPrimary)
                            Text(
                                "ID ${container.identity.deviceId.value.take(8).uppercase()}",
                                style = CineMeshTheme.typography.bodySmall,
                                color = palette.textTertiary,
                            )
                        }
                    }
                    Spacer(Modifier.size(Spacing.xs))
                    OutlinedTextField(
                        value = name,
                        onValueChange = { if (it.length <= 32) name = it },
                        label = { Text("Display name") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = palette.accent,
                            focusedLabelColor = palette.accent,
                            cursorColor = palette.accent,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    ActionButton(
                        label = "Save name",
                        enabled = name.isNotBlank() && name.trim() != container.identity.displayName,
                        onClick = {
                            container.identityStore.saveDisplayName(name.trim())
                            announce("Saved. Friends see the new name the next time CineMesh starts.")
                        },
                        tone = ActionTone.SECONDARY,
                    )
                }
            }

            item { SectionHeader(title = "What you share", supporting = "Share whole folders, then hide anything you'd rather keep back.") }
            item { SharedFoldersPanel(library = container.library, onAddFolder = onAddFolder) }

            item { SectionHeader(title = "Playback", supporting = "For older phones and for your privacy") }
            item {
                val software by container.prefs.softwareDecoding.collectAsState()
                val shareProgress by container.prefs.shareProgress.collectAsState()
                Panel {
                    SettingSwitch(
                        title = "Always use software decoding",
                        body = "Turn on if videos stutter, show green frames or won't start on this phone. " +
                            "CineMesh already switches automatically when the hardware refuses a file.",
                        checked = software,
                        onChange = {
                            container.prefs.setSoftwareDecoding(it)
                            PlayerSession.forceSoftware = it
                        },
                    )
                    SettingSwitch(
                        title = "Share my progress with the owner",
                        body = "When you watch a friend's film, they can see that you're watching and how far you got.",
                        checked = shareProgress,
                        onChange = { container.prefs.setShareProgress(it) },
                    )
                }
            }

            item { SectionHeader(title = "Privacy & security") }
            item {
                Panel {
                    Fact(Icons.Rounded.WifiTethering, "Local network only", "Films go phone-to-phone over your Wi-Fi or hotspot. No internet, no cloud, no account.")
                    Fact(Icons.Rounded.Lock, "Encrypted end to end", "Every connection is TLS 1.3, pinned to each friend's own key from the moment you paired.")
                    Fact(Icons.Rounded.Shield, "You approve every phone", "Nobody joins without the six-digit check and your tap. Remove anyone at any time.")
                    Fact(Icons.Rounded.Info, "No tracking", "No analytics, no ads, no crash reporting. Nothing about you leaves this phone.")
                }
            }

            item { SectionHeader(title = "About") }
            item {
                Panel {
                    Row(Modifier.fillMaxWidth()) {
                        Text("Version", color = palette.textSecondary, modifier = Modifier.weight(1f))
                        Text(BuildConfig.VERSION_NAME, color = palette.textPrimary)
                    }
                    Row(Modifier.fillMaxWidth()) {
                        Text("Ports", color = palette.textSecondary, modifier = Modifier.weight(1f))
                        Text("${Cinemesh.CONTROL_PORT}–${Cinemesh.PAIRING_PORT} TCP", color = palette.textPrimary)
                    }
                    Row(Modifier.fillMaxWidth()) {
                        Text("Streams per phone", color = palette.textSecondary, modifier = Modifier.weight(1f))
                        Text("${Cinemesh.MAX_STREAMS_PER_SOURCE}", color = palette.textPrimary)
                    }
                }
            }
        }
        BottomNav(selected = Tab.DEVICES, onSelect = onTabSelected)
    }
}

@Composable
private fun Fact(icon: ImageVector, title: String, body: String) {
    val palette = CineMeshTheme.colors
    Row(Modifier.padding(vertical = Spacing.xxs)) {
        androidx.compose.foundation.layout.Box(
            Modifier.size(36.dp).clip(CircleShape).background(palette.positiveQuiet),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, tint = palette.positive, modifier = Modifier.size(20.dp)) }
        Spacer(Modifier.width(Spacing.sm))
        Column {
            Text(title, style = CineMeshTheme.typography.titleMedium, color = palette.textPrimary)
            Text(body, style = CineMeshTheme.typography.bodySmall, color = palette.textSecondary)
        }
    }
}


@Composable
private fun SettingSwitch(title: String, body: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val palette = CineMeshTheme.colors
    androidx.compose.foundation.layout.Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = Spacing.xs),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = Spacing.sm)) {
            Text(title, style = CineMeshTheme.typography.titleSmall, color = palette.textPrimary)
            Text(body, style = CineMeshTheme.typography.bodySmall, color = palette.textSecondary)
        }
        androidx.compose.material3.Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = androidx.compose.material3.SwitchDefaults.colors(
                checkedThumbColor = palette.onAccent,
                checkedTrackColor = palette.accent,
                uncheckedThumbColor = palette.textTertiary,
                uncheckedTrackColor = palette.surface,
                uncheckedBorderColor = palette.hairline,
            ),
        )
    }
}
