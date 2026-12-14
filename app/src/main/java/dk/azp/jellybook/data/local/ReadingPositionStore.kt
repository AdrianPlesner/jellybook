package dk.azp.jellybook.data.local

import android.content.Context
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

/**
 * Where an ebook or comic was left. [locator] is the reader's own description of the spot (a chapter and offset, a page, a
 * panel) and only that reader interprets it; [progression] is how far through the whole book that is, from 0 to 1, which
 * is what the library shows and what decides "finished".
 */
@Serializable
data class ReadingPosition(
    val itemId: String,
    val locator: String,
    val progression: Float,
    val updatedAtEpochMs: Long,
    val pendingSync: Boolean = false,
)

class ReadingPositionStore(context: Context) {

    private val positions = JsonListPreference(context.jellybookDataStore, "reading_positions_json", ReadingPosition.serializer())

    val all: Flow<Map<String, ReadingPosition>> = positions.flow.map { list -> list.associateBy { it.itemId } }

    suspend fun get(itemId: String): ReadingPosition? = positions.read().firstOrNull { it.itemId == itemId }

    suspend fun readAll(): Map<String, ReadingPosition> = positions.read().associateBy { it.itemId }

    suspend fun pending(): List<ReadingPosition> = positions.read().filter { it.pendingSync }

    suspend fun save(entry: ReadingPosition) {
        positions.update { list ->
            (list.filterNot { it.itemId == entry.itemId } + entry).sortedByDescending { it.updatedAtEpochMs }.take(MAX_ENTRIES)
        }
    }

    suspend fun saveAll(entries: List<ReadingPosition>) {
        if (entries.isEmpty()) return
        val byId = entries.associateBy { it.itemId }
        positions.update { list ->
            (list.filterNot { it.itemId in byId } + entries).sortedByDescending { it.updatedAtEpochMs }.take(MAX_ENTRIES)
        }
    }

    suspend fun clearPending(itemId: String, updatedAtEpochMs: Long) {
        // Only if nothing newer was saved while the sync was in flight.
        positions.update { list ->
            list.map { if (it.itemId == itemId && it.updatedAtEpochMs == updatedAtEpochMs) it.copy(pendingSync = false) else it }
        }
    }

    private companion object {
        const val MAX_ENTRIES = 500
    }
}
