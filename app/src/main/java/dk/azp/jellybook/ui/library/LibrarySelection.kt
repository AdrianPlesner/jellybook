package dk.azp.jellybook.ui.library

import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistAddCheck
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FileDownloadOff
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlaylistRemove
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import dk.azp.jellybook.data.downloads.DownloadStatus
import dk.azp.jellybook.data.local.BookList
import dk.azp.jellybook.ui.formatBytes

/** What the selected books have in common, which decides the actions worth offering for them. */
data class SelectionSummary(
    val count: Int = 0,
    /** At least one has no offline copy yet, or its download failed. */
    val canDownload: Boolean = false,
    /** At least one has an offline copy, or one on its way. */
    val canRemoveDownload: Boolean = false,
    val canMarkFinished: Boolean = false,
    val canMarkUnstarted: Boolean = false,
    /** How many of the selected books each list already holds, by list id. */
    val inLists: Map<String, Int> = emptyMap(),
) {
    val isActive: Boolean get() = count > 0
}

fun summarize(entries: List<LibraryEntry>, lists: List<BookList>): SelectionSummary {
    if (entries.isEmpty()) return SelectionSummary()
    val ids = entries.map { it.book.id }.toSet()
    return SelectionSummary(
        count = entries.size,
        canDownload = entries.any(::needsDownload),
        canRemoveDownload = entries.any { it.download != null },
        canMarkFinished = entries.any { !it.isFinished },
        canMarkUnstarted = entries.any { it.isStarted || it.isFinished },
        inLists = lists.associate { list -> list.id to list.bookIds.count { it in ids } }.filterValues { it > 0 },
    )
}

fun needsDownload(entry: LibraryEntry): Boolean = entry.download == null || entry.download.status == DownloadStatus.FAILED

fun bookCount(count: Int): String = if (count == 1) "1 book" else "$count books"

/** Shown before downloading a selection over a metered network. */
data class BulkDownloadWarning(val count: Int, val knownBytes: Long, val allSizesKnown: Boolean, val onMobileData: Boolean)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionTopBar(
    summary: SelectionSummary,
    allSelected: Boolean,
    selectedList: BookList?,
    onClose: () -> Unit,
    onSelectAll: () -> Unit,
    onAddToLists: () -> Unit,
    onDownload: () -> Unit,
    onRemoveDownloads: () -> Unit,
    onMarkFinished: () -> Unit,
    onMarkUnstarted: () -> Unit,
    onRemoveFromList: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = "Clear selection") } },
        title = { Text("${summary.count} selected") },
        actions = {
            if (!allSelected) {
                IconButton(onClick = onSelectAll) { Icon(Icons.Filled.SelectAll, contentDescription = "Select all") }
            }
            IconButton(onClick = onAddToLists) { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = "Add to list") }
            if (summary.canDownload) {
                IconButton(onClick = onDownload) { Icon(Icons.Filled.Download, contentDescription = "Download") }
            }
            IconButton(onClick = { menuOpen = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More actions") }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                SelectionMenuItem("Mark as finished", Icons.Filled.DoneAll, summary.canMarkFinished) {
                    menuOpen = false
                    onMarkFinished()
                }
                SelectionMenuItem("Mark as not started", Icons.Filled.RestartAlt, summary.canMarkUnstarted) {
                    menuOpen = false
                    onMarkUnstarted()
                }
                SelectionMenuItem("Download", Icons.Filled.Download, summary.canDownload) {
                    menuOpen = false
                    onDownload()
                }
                SelectionMenuItem("Remove from device", Icons.Filled.FileDownloadOff, summary.canRemoveDownload) {
                    menuOpen = false
                    onRemoveDownloads()
                }
                SelectionMenuItem("Add to list", Icons.AutoMirrored.Filled.PlaylistAddCheck, enabled = true) {
                    menuOpen = false
                    onAddToLists()
                }
                if (selectedList != null) {
                    SelectionMenuItem("Remove from \"${selectedList.name}\"", Icons.Filled.PlaylistRemove, enabled = true) {
                        menuOpen = false
                        onRemoveFromList()
                    }
                }
            }
        },
    )
}

@Composable
private fun SelectionMenuItem(label: String, icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        leadingIcon = { Icon(icon, contentDescription = null) },
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
fun BulkDownloadDialog(warning: BulkDownloadWarning, onUseMetered: () -> Unit, onWaitForWifi: () -> Unit, onDismiss: () -> Unit) {
    val network = if (warning.onMobileData) "You are on mobile data." else "This network is metered, so the data may be charged."
    val size = when {
        warning.knownBytes <= 0 -> "Their size is not known."
        warning.allSizesKnown -> "Together they are ${formatBytes(warning.knownBytes)}."
        else -> "Those with a known size come to ${formatBytes(warning.knownBytes)}."
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Download ${bookCount(warning.count)} over ${if (warning.onMobileData) "mobile data" else "a metered network"}?") },
        text = { Text("$network $size\n\nWaiting for Wi-Fi queues them now and starts them by themselves once you are connected.") },
        confirmButton = { TextButton(onClick = onWaitForWifi) { Text("Wait for Wi-Fi") } },
        dismissButton = {
            Row {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                TextButton(onClick = onUseMetered) { Text(if (warning.onMobileData) "Use mobile data" else "Download now") }
            }
        },
    )
}

@Composable
fun RemoveDownloadsDialog(count: Int, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remove ${bookCount(count)} from this device?") },
        text = { Text("The offline copies are deleted. The books stay on the server, and your progress, bookmarks and lists are kept.") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Remove") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
