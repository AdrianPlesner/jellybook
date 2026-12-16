package dk.azp.jellybook.data.progress

import android.util.Log
import dk.azp.jellybook.data.BookRepository
import dk.azp.jellybook.data.Connectivity
import dk.azp.jellybook.data.jellyfin.JellyfinClient
import dk.azp.jellybook.data.jellyfin.JellyfinException
import dk.azp.jellybook.data.jellyfin.PlaybackStartInfo
import dk.azp.jellybook.data.jellyfin.PlaybackStopInfo
import dk.azp.jellybook.data.jellyfin.UpdateUserItemDataDto
import dk.azp.jellybook.data.jellyfin.msToTicks
import dk.azp.jellybook.data.local.LocalProgress
import dk.azp.jellybook.data.local.OpenPlaySession
import dk.azp.jellybook.data.local.ProgressConflict
import dk.azp.jellybook.data.local.ProgressStore
import dk.azp.jellybook.data.local.ServerSession
import dk.azp.jellybook.data.local.SessionStore
import dk.azp.jellybook.data.model.Book
import dk.azp.jellybook.data.model.PartPosition
import dk.azp.jellybook.data.model.PlaybackTarget
import dk.azp.jellybook.data.model.RemoteProgress
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps the listening position on the device and on the Jellyfin server in step.
 *
 * Positions are stored on the device per book, on the book's own timeline. Jellyfin has no place to put a book-level
 * position for a multi-file book, so reports go to the part that is playing, and the book position is reassembled from the
 * parts' user data. Live playback reports through the session API (so the server shows "now playing" and applies its own
 * played/resume rules) and additionally writes the exact position through the user-data endpoint, which Jellyfin's
 * audiobook heuristics would otherwise round away. Positions recorded while offline are flagged and pushed later; when the
 * server position moved in the meantime the two checkpoints are surfaced as a conflict for the user to decide.
 */
class ProgressRepository(
    private val client: JellyfinClient,
    private val bookRepository: BookRepository,
    private val sessionStore: SessionStore,
    private val progressStore: ProgressStore,
    private val connectivity: Connectivity,
) {

    sealed interface StartPosition {
        data class Resolved(val positionMs: Long) : StartPosition

        data class Conflict(val conflict: ProgressConflict) : StartPosition
    }

    data class AppliedCheckpoint(val bookId: String, val positionMs: Long)

    enum class ReportKind { START, PROGRESS, PAUSE, STOP, PART_FINISHED, BOOK_FINISHED }

    /** What became of the user's answer to a conflict once the dialog closed. */
    enum class Resolution { SYNCED, PENDING }

    private val syncMutex = Mutex()
    private val reportOrder = Mutex()
    private val pushOrder = Mutex()

    @Volatile
    private var latestReport = 0L
    private val appliedCheckpoints = MutableSharedFlow<AppliedCheckpoint>(extraBufferCapacity = 8)

    val conflicts: Flow<List<ProgressConflict>> = progressStore.pendingConflicts

    val localProgress: Flow<Map<String, LocalProgress>> = progressStore.all

    /** Emits after a conflict is resolved so an active player can jump to the chosen checkpoint. */
    val checkpointApplied: SharedFlow<AppliedCheckpoint> = appliedCheckpoints

    suspend fun localProgress(bookId: String): LocalProgress? = progressStore.get(bookId)

    suspend fun mostRecentlyPlayed(): LocalProgress? = progressStore.mostRecent()

    suspend fun resolveStartPosition(book: Book): StartPosition {
        val local = progressStore.get(book.id)
        val remote = book.remoteProgress()
        val duration = book.durationMs
        return when {
            remote == null -> StartPosition.Resolved(local?.positionMs ?: 0L)
            local == null -> {
                adoptRemote(book, remote)
                StartPosition.Resolved(remote.effectivePositionMs(duration))
            }

            !local.pendingSync -> {
                if (Checkpoints.serverUnchanged(local, remote, duration)) {
                    StartPosition.Resolved(local.positionMs)
                } else {
                    adoptRemote(book, remote)
                    StartPosition.Resolved(remote.effectivePositionMs(duration))
                }
            }

            Checkpoints.canPush(local, remote, duration) -> {
                sessionStore.currentSession()?.let { session -> runCatching { pushLocal(session, book, local) } }
                StartPosition.Resolved(local.positionMs)
            }

            else -> {
                val conflict = conflictOf(local, remote, duration)
                progressStore.addConflict(conflict)
                StartPosition.Conflict(conflict)
            }
        }
    }

    suspend fun onPlaybackStarted(target: PlaybackTarget, playSessionId: String, positionInPartMs: Long) =
        report(target, playSessionId, positionInPartMs, ReportKind.START)

    suspend fun onPlaybackProgress(target: PlaybackTarget, playSessionId: String, positionInPartMs: Long, paused: Boolean) =
        report(target, playSessionId, positionInPartMs, if (paused) ReportKind.PAUSE else ReportKind.PROGRESS)

    suspend fun onPlaybackStopped(target: PlaybackTarget, playSessionId: String, positionInPartMs: Long) =
        report(target, playSessionId, positionInPartMs, ReportKind.STOP)

    /** A part played to its end. The book counts as finished only when that part was the last one. */
    suspend fun onPartFinished(target: PlaybackTarget, playSessionId: String) {
        val kind = if (target.isLastPart) ReportKind.BOOK_FINISHED else ReportKind.PART_FINISHED
        report(target, playSessionId, target.partDurationMs, kind)
    }

    /** Pushes positions recorded while offline, recording a conflict for any book the server moved in the meantime. */
    suspend fun flushPending() {
        syncMutex.withLock { flushPendingLocked() }
    }

    private suspend fun flushPendingLocked() {
        val session = sessionStore.currentSession() ?: return
        if (!connectivity.isOnline()) return
        var reachable = true
        for (local in progressStore.pending()) {
            if (!reachable || progressStore.conflict(local.itemId) != null) continue
            try {
                val book = bookRepository.book(local.itemId)
                val remote = book.remoteProgress()
                val duration = if (book.durationMs > 0) book.durationMs else local.durationMs
                if (Checkpoints.canPush(local, remote, duration)) {
                    pushLocal(session, book, local)
                } else {
                    progressStore.addConflict(conflictOf(local, remote, duration))
                }
            } catch (e: JellyfinException) {
                if (e.statusCode == 404) {
                    progressStore.update(local.itemId) { it.copy(pendingSync = false) }
                } else {
                    Log.w(TAG, "Could not sync ${local.title}", e)
                    reachable = false
                }
            } catch (e: IOException) {
                Log.w(TAG, "Server unreachable while syncing ${local.title}", e)
                reachable = false
            }
        }
    }

    /**
     * Applies the user's answer to a conflict. The answer is stored and the conflict cleared before anything touches the
     * network, so the dialog closes at once even on a poor connection; keeping this device's position then pushes it.
     */
    suspend fun resolveConflict(bookId: String, keepLocal: Boolean): Resolution {
        val conflict = progressStore.conflict(bookId) ?: return Resolution.SYNCED
        val chosen = if (keepLocal) conflict.localPositionMs else conflict.serverPositionMs
        val now = System.currentTimeMillis()
        if (keepLocal) {
            // Seen and overruled: a later sync that finds the server still there pushes over it rather than asking again.
            progressStore.update(bookId) { entry -> entry.copy(pendingSync = true, overruledServerPositionMs = conflict.serverPositionMs) }
        } else {
            progressStore.update(bookId) { entry ->
                entry.copy(
                    positionMs = chosen,
                    updatedAtEpochMs = now,
                    finished = false,
                    pendingSync = false,
                    serverPositionMs = chosen,
                    overruledServerPositionMs = null,
                )
            }
        }
        progressStore.removeConflict(bookId)
        appliedCheckpoints.tryEmit(AppliedCheckpoint(bookId, chosen))
        return if (keepLocal) pushNow(bookId) else Resolution.SYNCED
    }

    private suspend fun pushNow(bookId: String): Resolution = syncMutex.withLock {
        val session = sessionStore.currentSession() ?: return@withLock Resolution.PENDING
        val local = progressStore.get(bookId) ?: return@withLock Resolution.PENDING
        if (!local.pendingSync) return@withLock Resolution.SYNCED
        if (!connectivity.isOnline()) return@withLock Resolution.PENDING
        try {
            pushLocal(session, bookRepository.book(bookId), local)
            Resolution.SYNCED
        } catch (e: IOException) {
            Log.w(TAG, "Kept checkpoint stays pending; push failed", e)
            Resolution.PENDING
        }
    }

    /**
     * Marks a book listened to the end, or not started. The user is deciding rather than reporting a position, so this
     * replaces what either side held and drops any conflict waiting for an answer. Offline, it is pushed later like any
     * other position.
     */
    suspend fun setFinished(book: Book, finished: Boolean) = syncMutex.withLock {
        val previous = progressStore.get(book.id)
        val duration = if (book.durationMs > 0) book.durationMs else previous?.durationMs ?: 0L
        val entry = LocalProgress(
            itemId = book.id,
            title = book.title,
            author = book.author,
            imageTag = book.imageTag,
            imageItemId = book.imageItemId,
            positionMs = if (finished) duration else 0L,
            durationMs = duration,
            // Not now: marking is not listening, and the newest entry is what the mini player offers to resume.
            updatedAtEpochMs = previous?.updatedAtEpochMs ?: 0L,
            finished = finished,
            pendingSync = true,
            serverPositionMs = previous?.serverPositionMs,
            overruledServerPositionMs = previous?.overruledServerPositionMs,
            openSession = previous?.openSession,
        )
        progressStore.save(entry)
        progressStore.removeConflict(book.id)
        val session = sessionStore.currentSession() ?: return@withLock
        if (!connectivity.isOnline() || book.parts.isEmpty()) return@withLock
        try {
            pushLocal(session, book, entry)
        } catch (e: IOException) {
            Log.w(TAG, "Could not mark ${book.title}; will retry when online", e)
        }
    }

    suspend fun clearLocalData() = progressStore.clear()

    /**
     * Saves a position on the device, then sends it. Saving never waits for the network. Sending is one request at a time:
     * on a poor connection a request can hang for a minute, and heartbeats piling up behind it could reach the server out
     * of order and move it backwards. A heartbeat overtaken by a newer report while it waited is dropped.
     */
    private suspend fun report(target: PlaybackTarget, playSessionId: String, positionInPartMs: Long, kind: ReportKind) {
        val (ticket, bookPosition) = reportOrder.withLock { saveReport(target, positionInPartMs, kind) }
        val session = sessionStore.currentSession() ?: return
        if (!connectivity.isOnline()) return
        pushOrder.withLock {
            if (kind in SUPERSEDABLE && ticket != latestReport) return
            try {
                pushLive(session, target, playSessionId, positionInPartMs, kind)
                // A newer position saved meanwhile without being sent (the network dropped) still needs sending.
                progressStore.update(target.bookId) {
                    it.copy(
                        pendingSync = it.positionMs != bookPosition,
                        serverPositionMs = bookPosition,
                        overruledServerPositionMs = null,
                        // A start or heartbeat that got through leaves the session open on the server until its stop does.
                        openSession = if (kind in OPENS_SESSION) OpenPlaySession(target.partItemId, playSessionId) else null,
                    )
                }
            } catch (e: IOException) {
                Log.w(TAG, "Progress report failed; will retry when online", e)
            }
        }
    }

    private suspend fun saveReport(target: PlaybackTarget, positionInPartMs: Long, kind: ReportKind): Pair<Long, Long> {
        val now = System.currentTimeMillis()
        val previous = progressStore.get(target.bookId)
        val bookDuration = if (target.bookDurationMs > 0) target.bookDurationMs else previous?.durationMs ?: 0L
        val bookPosition = if (kind == ReportKind.BOOK_FINISHED) bookDuration else target.bookPositionMs(positionInPartMs)
        progressStore.save(
            LocalProgress(
                itemId = target.bookId,
                title = target.bookTitle,
                author = target.author,
                imageTag = target.imageTag,
                imageItemId = target.imageItemId,
                positionMs = bookPosition,
                durationMs = bookDuration,
                updatedAtEpochMs = now,
                finished = kind == ReportKind.BOOK_FINISHED,
                pendingSync = true,
                serverPositionMs = previous?.serverPositionMs,
                overruledServerPositionMs = previous?.overruledServerPositionMs,
                openSession = previous?.openSession,
            ),
        )
        latestReport += 1
        return latestReport to bookPosition
    }

    private suspend fun pushLive(
        session: ServerSession,
        target: PlaybackTarget,
        playSessionId: String,
        positionInPartMs: Long,
        kind: ReportKind,
    ) {
        val ticks = positionInPartMs.msToTicks()
        val startInfo = PlaybackStartInfo(
            itemId = target.partItemId,
            mediaSourceId = null,
            playSessionId = playSessionId,
            positionTicks = ticks,
            isPaused = kind == ReportKind.PAUSE,
        )
        when (kind) {
            ReportKind.START -> client.reportPlaybackStart(session.serverUrl, startInfo)
            ReportKind.PROGRESS, ReportKind.PAUSE -> client.reportPlaybackProgress(session.serverUrl, startInfo)
            ReportKind.STOP, ReportKind.PART_FINISHED, ReportKind.BOOK_FINISHED ->
                client.reportPlaybackStopped(session.serverUrl, PlaybackStopInfo(target.partItemId, null, playSessionId, ticks))
        }
        if (kind == ReportKind.START) return
        val finishedPart = kind == ReportKind.PART_FINISHED || kind == ReportKind.BOOK_FINISHED
        writePosition(session, target.partItemId, positionInPartMs, played = finishedPart)
    }

    /**
     * Writes a book position by placing it in the part that holds it. Everything before that part is marked played, so any
     * client (including Jellyfin's own web UI) resumes in the right place.
     */
    private suspend fun pushLocal(session: ServerSession, book: Book, local: LocalProgress) {
        val split = book.toPartPosition(local.positionMs)
        // Back at the very start: every part is unplayed again, which writing a position alone would not undo.
        val restart = !local.finished && local.positionMs == 0L
        local.openSession?.let { open -> closeSession(session, book, open, local, split) }
        for (part in book.parts) {
            when {
                restart -> resetPosition(session, part.itemId)
                local.finished || part.index < split.partIndex -> writePosition(session, part.itemId, 0, played = true)
                part.index == split.partIndex -> writePosition(session, part.itemId, split.offsetMs, played = false)
                else -> Unit
            }
        }
        progressStore.update(local.itemId) {
            it.copy(
                pendingSync = false,
                serverPositionMs = local.positionMs,
                overruledServerPositionMs = null,
                openSession = null
            )
        }
    }

    /**
     * Stops a session the server still holds open, at this device's position, so the server does not later close it by
     * itself with the stale position it last heard. The positions written after this set every part's final state.
     */
    private suspend fun closeSession(session: ServerSession, book: Book, open: OpenPlaySession, local: LocalProgress, split: PartPosition) {
        val part = book.parts.firstOrNull { it.itemId == open.partItemId } ?: return
        val positionMs = Checkpoints.closingPositionMs(part.index, part.durationMs, split, finished = local.finished)
        client.reportPlaybackStopped(session.serverUrl, PlaybackStopInfo(open.partItemId, null, open.playSessionId, positionMs.msToTicks()))
    }

    private suspend fun writePosition(session: ServerSession, itemId: String, positionMs: Long, played: Boolean) {
        val update = if (played) {
            UpdateUserItemDataDto(playbackPositionTicks = 0, played = true)
        } else {
            UpdateUserItemDataDto(playbackPositionTicks = positionMs.msToTicks())
        }
        val result = client.updateUserData(session.serverUrl, session.userId, itemId, update)
        if (result == null) {
            val stopInfo = PlaybackStopInfo(itemId, null, UUID.randomUUID().toString(), positionMs.msToTicks())
            client.reportPlaybackStopped(session.serverUrl, stopInfo)
        }
    }

    private suspend fun resetPosition(session: ServerSession, itemId: String) {
        val result = client.updateUserData(session.serverUrl, session.userId, itemId, UpdateUserItemDataDto(playbackPositionTicks = 0, played = false))
        if (result == null) client.reportPlaybackStopped(session.serverUrl, PlaybackStopInfo(itemId, null, UUID.randomUUID().toString(), 0))
    }

    private suspend fun adoptRemote(book: Book, remote: RemoteProgress) {
        val position = remote.effectivePositionMs(book.durationMs)
        progressStore.save(
            LocalProgress(
                itemId = book.id,
                title = book.title,
                author = book.author,
                imageTag = book.imageTag,
                imageItemId = book.imageItemId,
                positionMs = position,
                durationMs = book.durationMs,
                updatedAtEpochMs = remote.lastPlayedEpochMs ?: System.currentTimeMillis(),
                finished = remote.played,
                pendingSync = false,
                serverPositionMs = position,
            ),
        )
    }

    private fun conflictOf(local: LocalProgress, remote: RemoteProgress?, durationMs: Long): ProgressConflict = ProgressConflict(
        itemId = local.itemId,
        title = local.title,
        durationMs = durationMs,
        localPositionMs = local.positionMs,
        localUpdatedAtEpochMs = local.updatedAtEpochMs,
        serverPositionMs = remote?.effectivePositionMs(durationMs) ?: 0L,
        serverUpdatedAtEpochMs = remote?.lastPlayedEpochMs,
    )

    private companion object {
        const val TAG = "ProgressRepository"

        /** Reports that only restate a position; a newer one makes them pointless. */
        val SUPERSEDABLE = setOf(ReportKind.PROGRESS, ReportKind.PAUSE)

        /** Reports after which the server holds the session open; the others stop it. */
        val OPENS_SESSION = setOf(ReportKind.START, ReportKind.PROGRESS, ReportKind.PAUSE)
    }
}
