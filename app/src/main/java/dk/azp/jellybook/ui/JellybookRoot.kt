package dk.azp.jellybook.ui

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dk.azp.jellybook.AppContainer
import dk.azp.jellybook.data.local.ProgressConflict
import dk.azp.jellybook.data.local.ServerSession
import dk.azp.jellybook.data.progress.ProgressRepository
import dk.azp.jellybook.ui.book.BookScreen
import dk.azp.jellybook.ui.library.LibraryScreen
import dk.azp.jellybook.ui.login.LoginScreen
import dk.azp.jellybook.ui.player.MiniPlayerBar
import dk.azp.jellybook.ui.reader.ReaderScreen
import dk.azp.jellybook.ui.theme.JellybookTheme
import kotlinx.coroutines.launch

private sealed interface SessionUi {
    data object Loading : SessionUi

    data object SignedOut : SessionUi

    data class SignedIn(val session: ServerSession) : SessionUi
}

@Composable
fun JellybookRoot(container: AppContainer) {
    val sessionUi by produceState<SessionUi>(SessionUi.Loading) {
        container.sessionStore.session.collect { value = if (it == null) SessionUi.SignedOut else SessionUi.SignedIn(it) }
    }
    JellybookTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            when (sessionUi) {
                SessionUi.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                SessionUi.SignedOut -> LoginScreen(container)
                is SessionUi.SignedIn -> SignedInContent(container)
            }
        }
    }
}

@Composable
private fun SignedInContent(container: AppContainer) {
    var openBookId by rememberSaveable { mutableStateOf<String?>(null) }
    var readingBookId by rememberSaveable { mutableStateOf<String?>(null) }
    var deferredConflictIds by remember { mutableStateOf(emptySet<String>()) }
    val conflicts by container.progressRepository.conflicts.collectAsStateWithLifecycle(emptyList())
    val appContext = LocalContext.current.applicationContext

    BackHandler(enabled = openBookId != null && readingBookId == null) { openBookId = null }

    val bookId = openBookId
    val readingId = readingBookId
    val miniPlayer: @Composable () -> Unit = { MiniPlayerBar(container, openBookId = bookId, onOpenBook = { openBookId = it }) }
    when {
        // Ebooks and comics open straight into the reader, which handles its own back press.
        readingId != null -> ReaderScreen(container, readingId, onBack = { readingBookId = null })
        bookId == null -> LibraryScreen(
            container,
            onOpenBook = { book -> if (book.isReadable) readingBookId = book.id else openBookId = book.id },
            bottomBar = miniPlayer,
        )

        else -> BookScreen(container, bookId, onBack = { openBookId = null }, bottomBar = miniPlayer)
    }

    // Audiobook checkpoints wait until the reader is closed rather than lighting up a page being read in the dark.
    conflicts.firstOrNull { it.itemId !in deferredConflictIds }?.takeIf { readingId == null }?.let { conflict ->
        ProgressConflictDialog(
            conflict = conflict,
            onKeepLocal = { resolveConflict(container, appContext, conflict, keepLocal = true) },
            onKeepServer = { resolveConflict(container, appContext, conflict, keepLocal = false) },
            onLater = { deferredConflictIds = deferredConflictIds + conflict.itemId },
        )
    }
}

/**
 * Applies the answer and says what happened. The dialog closes as soon as the answer is stored; the message then confirms
 * the choice and, for this device's position, whether it reached the server or waits for a connection. This runs on the
 * app's scope so the outcome is still reported after leaving the screen.
 */
private fun resolveConflict(container: AppContainer, context: Context, conflict: ProgressConflict, keepLocal: Boolean) {
    container.appScope.launch {
        val outcome = container.progressRepository.resolveConflict(conflict.itemId, keepLocal)
        val message = when {
            !keepLocal -> "Continuing from the server's position, ${formatClock(conflict.serverPositionMs)}"
            outcome == ProgressRepository.Resolution.SYNCED -> "Kept this device's position, ${formatClock(conflict.localPositionMs)}, and synced it"
            else -> "Kept this device's position, ${formatClock(conflict.localPositionMs)}. It syncs when the server is reachable"
        }
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }
}
