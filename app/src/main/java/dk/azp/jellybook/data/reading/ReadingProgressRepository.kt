package dk.azp.jellybook.data.reading

import android.util.Log
import dk.azp.jellybook.data.Connectivity
import dk.azp.jellybook.data.jellyfin.JellyfinClient
import dk.azp.jellybook.data.jellyfin.UpdateUserItemDataDto
import dk.azp.jellybook.data.local.ReadingPosition
import dk.azp.jellybook.data.local.ReadingPositionStore
import dk.azp.jellybook.data.local.SessionStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Reading positions in ebooks and comics. Every page turn is saved on the device first; the newest position per book is
 * mirrored into the user's Jellyfin display preferences, like bookmarks, so reading follows the user to another device.
 *
 * Jellyfin's own resume position is a time, which means nothing for a book that is read, so it is not used. The newer of
 * the two copies wins. A book read to the end is also marked played on the server, so Jellyfin's own interface agrees.
 */
class ReadingProgressRepository(
    private val client: JellyfinClient,
    private val sessionStore: SessionStore,
    private val store: ReadingPositionStore,
    private val connectivity: Connectivity,
) {

    @Serializable
    private data class RemotePosition(val locator: String, val progression: Float, val updatedAtEpochMs: Long)

    private val json = Json { ignoreUnknownKeys = true }
    private val syncMutex = Mutex()

    val positions: Flow<Map<String, ReadingPosition>> = store.all

    suspend fun position(itemId: String): ReadingPosition? = store.get(itemId)

    /** Records a position locally; [sync] or [flushPending] publish it. */
    suspend fun save(itemId: String, locator: String, progression: Float) {
        store.save(ReadingPosition(itemId, locator, progression.coerceIn(0f, 1f), System.currentTimeMillis(), pendingSync = true))
    }

    suspend fun sync(itemId: String) = syncMutex.withLock { syncLocked(setOf(itemId)) }

    /**
     * Marks a book read to the end, or not started. Finished keeps the place it was left at, so opening it again goes
     * there; not started forgets the place, so it opens on the first page. Jellyfin's played flag follows either way.
     */
    suspend fun setFinished(itemId: String, finished: Boolean) {
        val locator = if (finished) store.get(itemId)?.locator.orEmpty() else ""
        save(itemId, locator, if (finished) 1f else 0f)
        sync(itemId)
        // Syncing marks a finished book played; nothing there unmarks one.
        if (!finished) setPlayed(itemId, played = false)
    }

    suspend fun flushPending() = syncMutex.withLock {
        val ids = store.pending().map { it.itemId }.toSet()
        if (ids.isNotEmpty()) syncLocked(ids)
    }

    /** Pulls every position the server holds, so a book read on another device shows its progress in the library. */
    suspend fun pullAll() = syncMutex.withLock { syncLocked(null) }

    private suspend fun syncLocked(only: Set<String>?) {
        val session = sessionStore.currentSession() ?: return
        if (!connectivity.isOnline()) return
        try {
            val preferences = client.displayPreferences(session.serverUrl, session.userId)
            val customPrefs = preferences[CUSTOM_PREFS] as? JsonObject ?: JsonObject(emptyMap())
            val remote = customPrefs
                .filterKeys { it.startsWith(KEY_PREFIX) }
                .mapNotNull { (key, value) ->
                    val decoded = value.jsonPrimitive.contentOrNull?.let(::decode) ?: return@mapNotNull null
                    key.removePrefix(KEY_PREFIX) to decoded
                }
                .toMap()
            val localById = store.readAll()
            val ids = only ?: (remote.keys + localById.filterValues { it.pendingSync }.keys)

            val pulled = mutableListOf<ReadingPosition>()
            val pushed = mutableMapOf<String, ReadingPosition>()
            val settled = mutableListOf<ReadingPosition>()
            for (id in ids) {
                val mine = localById[id]
                val theirs = remote[id]
                when {
                    theirs != null && (mine == null || theirs.updatedAtEpochMs > mine.updatedAtEpochMs) ->
                        pulled += ReadingPosition(id, theirs.locator, theirs.progression, theirs.updatedAtEpochMs, pendingSync = false)

                    mine != null && mine.pendingSync && (theirs == null || mine.updatedAtEpochMs > theirs.updatedAtEpochMs) ->
                        pushed[id] = mine

                    mine != null && mine.pendingSync -> settled += mine
                }
            }
            store.saveAll(pulled)
            if (pushed.isNotEmpty()) {
                val additions = pushed.map { (id, position) ->
                    "$KEY_PREFIX$id" to JsonPrimitive(
                        json.encodeToString(RemotePosition.serializer(), RemotePosition(position.locator, position.progression, position.updatedAtEpochMs)),
                    )
                }
                val updatedCustomPrefs = JsonObject(customPrefs + additions)
                client.updateDisplayPreferences(session.serverUrl, session.userId, JsonObject(preferences + (CUSTOM_PREFS to updatedCustomPrefs)))
            }
            (pushed.values + settled).forEach { store.clearPending(it.itemId, it.updatedAtEpochMs) }
            pushed.values
                .filter { it.progression >= FINISHED && (remote[it.itemId]?.progression ?: 0f) < FINISHED }
                .forEach { markPlayed(session.serverUrl, session.userId, it.itemId) }
        } catch (e: IOException) {
            Log.w(TAG, "Reading position sync deferred", e)
        }
    }

    private suspend fun setPlayed(itemId: String, played: Boolean) {
        val session = sessionStore.currentSession() ?: return
        if (!connectivity.isOnline()) return
        try {
            client.updateUserData(session.serverUrl, session.userId, itemId, UpdateUserItemDataDto(played = played))
        } catch (e: IOException) {
            Log.w(TAG, "Could not mark $itemId as unread", e)
        }
    }

    private suspend fun markPlayed(serverUrl: String, userId: String, itemId: String) {
        try {
            client.updateUserData(serverUrl, userId, itemId, UpdateUserItemDataDto(played = true))
        } catch (e: IOException) {
            Log.w(TAG, "Could not mark $itemId as read", e)
        }
    }

    private fun decode(raw: String): RemotePosition? = runCatching { json.decodeFromString(RemotePosition.serializer(), raw) }.getOrNull()

    companion object {
        /** A book counts as finished once its last page is reached. */
        const val FINISHED = 0.995f

        private const val TAG = "ReadingProgress"
        private const val CUSTOM_PREFS = "CustomPrefs"
        private const val KEY_PREFIX = "reading."
    }
}
