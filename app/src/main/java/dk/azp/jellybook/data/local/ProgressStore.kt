package dk.azp.jellybook.data.local

import android.content.Context
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

/**
 * The listening position known on this device, on the book's own timeline and keyed by book id, so a multi-file book has one
 * entry rather than one per file. `serverPositionMs` is the server position as of the last successful sync and is what lets
 * us tell "the server moved because another device listened" apart from "the server still has what we wrote".
 */
@Serializable
data class LocalProgress(
    val itemId: String,
    val title: String,
    val author: String? = null,
    val imageTag: String? = null,
    val imageItemId: String? = null,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAtEpochMs: Long,
    val finished: Boolean = false,
    val pendingSync: Boolean = false,
    val serverPositionMs: Long? = null,
    /**
     * A server position the user chose to replace with this device's in a conflict, until that push lands. A server still
     * there is overwritten without asking again; anything else it moved to since is a new conflict.
     */
    val overruledServerPositionMs: Long? = null,
    /**
     * A play session the server still holds open because its stop never got through, typically because the connection
     * dropped mid-listen. Jellyfin closes such a session by itself after some minutes of silence and saves the last position
     * it heard as the book's progress, undoing whatever was synced since. The next sync closes it with this device's.
     */
    val openSession: OpenPlaySession? = null,
)

/** A play session as the server knows it: the part being played and the session's id. */
@Serializable
data class OpenPlaySession(val partItemId: String, val playSessionId: String)

@Serializable
data class ProgressConflict(
    val itemId: String,
    val title: String,
    val durationMs: Long,
    val localPositionMs: Long,
    val localUpdatedAtEpochMs: Long,
    val serverPositionMs: Long,
    val serverUpdatedAtEpochMs: Long? = null,
)

class ProgressStore(context: Context) {

    private val progress = JsonListPreference(context.jellybookDataStore, "progress_json", LocalProgress.serializer())
    private val conflicts = JsonListPreference(context.jellybookDataStore, "progress_conflicts_json", ProgressConflict.serializer())

    val all: Flow<Map<String, LocalProgress>> = progress.flow.map { list -> list.associateBy { it.itemId } }

    val pendingConflicts: Flow<List<ProgressConflict>> = conflicts.flow

    suspend fun get(itemId: String): LocalProgress? = progress.read().firstOrNull { it.itemId == itemId }

    suspend fun mostRecent(): LocalProgress? = progress.read().maxByOrNull { it.updatedAtEpochMs }

    suspend fun pending(): List<LocalProgress> = progress.read().filter { it.pendingSync }

    /** Keeps the newest [MAX_ENTRIES], but never drops one the server has not seen yet. */
    suspend fun save(entry: LocalProgress) {
        progress.update { list ->
            val sorted = (list.filterNot { it.itemId == entry.itemId } + entry).sortedByDescending { it.updatedAtEpochMs }
            sorted.take(MAX_ENTRIES) + sorted.drop(MAX_ENTRIES).filter { it.pendingSync }
        }
    }

    suspend fun update(itemId: String, transform: (LocalProgress) -> LocalProgress) {
        progress.update { list -> list.map { if (it.itemId == itemId) transform(it) else it } }
    }

    suspend fun conflict(itemId: String): ProgressConflict? = conflicts.read().firstOrNull { it.itemId == itemId }

    suspend fun addConflict(conflict: ProgressConflict) {
        conflicts.update { list -> list.filterNot { it.itemId == conflict.itemId } + conflict }
    }

    suspend fun removeConflict(itemId: String) {
        conflicts.update { list -> list.filterNot { it.itemId == itemId } }
    }

    suspend fun clear() {
        progress.clear()
        conflicts.clear()
    }

    private companion object {
        const val MAX_ENTRIES = 300
    }
}
