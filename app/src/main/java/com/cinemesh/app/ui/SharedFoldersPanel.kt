package com.cinemesh.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cinemesh.core.designsystem.component.ActionButton
import com.cinemesh.core.designsystem.component.ActionTone
import com.cinemesh.core.designsystem.component.Hairline
import com.cinemesh.core.designsystem.component.Panel
import com.cinemesh.core.designsystem.component.ToggleRow
import com.cinemesh.core.designsystem.theme.CineMeshTheme
import com.cinemesh.core.designsystem.theme.Spacing
import com.cinemesh.core.domain.LibraryRepository
import kotlinx.coroutines.launch

/**
 * The owner's side of sharing: which folders are published, and how much of each one is.
 *
 * A folder is the unit the user chose in the picker, so it is the unit of the switch. The per-title
 * decision lives on the title's own sheet in the library, where the film is — this panel answers the
 * coarse question ("is this folder out there at all"), the per-folder count, and the total, which is
 * the number a person actually wants before a friend opens their library.
 */
@Composable
internal fun SharedFoldersPanel(library: LibraryRepository, onAddFolder: () -> Unit) {
    val palette = CineMeshTheme.colors
    val folders by library.folders.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val total = folders.sumOf { it.titleCount }
    val visible = folders.sumOf { it.sharedCount }

    Panel {
        Text(
            text = when {
                folders.isEmpty() -> "No folder yet. Pick one and the videos inside it appear here."
                total == 0 -> "Nothing found in those folders yet."
                else -> "$visible of $total titles are visible to your group."
            },
            style = CineMeshTheme.typography.bodyMedium,
            color = palette.textSecondary,
        )
        folders.forEach { folder ->
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                ToggleRow(
                    label = folder.name,
                    checked = folder.shared,
                    supporting = when {
                        folder.titleCount == 0 -> "No videos in this folder"
                        folder.titleCount == 1 -> "1 title, ${folder.sharedCount} shared"
                        else -> "${folder.titleCount} titles, ${folder.sharedCount} shared"
                    },
                    onCheckedChange = { shared ->
                        scope.launch { library.setFolderShared(folder.treeUri, shared) }
                    },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    ActionButton(
                        label = "Stop using this folder",
                        onClick = { scope.launch { library.removeFolder(folder.treeUri) } },
                        tone = ActionTone.QUIET,
                    )
                }
            }
        }
        Box(modifier = Modifier.padding(vertical = Spacing.xs)) { Hairline() }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ActionButton(label = "Add a folder", onClick = onAddFolder, tone = ActionTone.PRIMARY)
        }
        Text(
            text = "Friends only ever see titles you share. File names and folders never leave this phone, " +
                "and hiding a title stops any stream of it straight away.",
            style = CineMeshTheme.typography.bodySmall,
            color = palette.textTertiary,
        )
    }
}
