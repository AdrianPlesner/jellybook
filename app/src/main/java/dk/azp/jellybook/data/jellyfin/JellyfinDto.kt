package dk.azp.jellybook.data.jellyfin

import dk.azp.jellybook.data.model.ReadingFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val TICKS_PER_MS = 10_000L

fun Long.ticksToMs(): Long = this / TICKS_PER_MS

fun Long.msToTicks(): Long = this * TICKS_PER_MS

@Serializable
data class PublicSystemInfo(
    @SerialName("ServerName") val serverName: String? = null,
    @SerialName("Version") val version: String? = null,
    @SerialName("Id") val id: String? = null,
)

@Serializable
data class AuthenticateUserByName(
    @SerialName("Username") val username: String,
    @SerialName("Pw") val pw: String,
)

@Serializable
data class AuthenticationResult(
    @SerialName("User") val user: UserDto,
    @SerialName("AccessToken") val accessToken: String,
    @SerialName("ServerId") val serverId: String? = null,
)

@Serializable
data class UserDto(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String? = null,
)

@Serializable
data class BaseItemDtoQueryResult(
    @SerialName("Items") val items: List<BaseItemDto> = emptyList(),
    @SerialName("TotalRecordCount") val totalRecordCount: Int = 0,
)

@Serializable
data class BaseItemDto(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String? = null,
    @SerialName("Type") val type: String? = null,
    @SerialName("IsFolder") val isFolder: Boolean = false,
    @SerialName("ChildCount") val childCount: Int? = null,
    @SerialName("CollectionType") val collectionType: String? = null,
    @SerialName("Container") val container: String? = null,
    @SerialName("Path") val path: String? = null,
    @SerialName("Overview") val overview: String? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("ProductionYear") val productionYear: Int? = null,
    @SerialName("PremiereDate") val premiereDate: String? = null,
    @SerialName("IndexNumber") val indexNumber: Int? = null,
    @SerialName("ParentIndexNumber") val parentIndexNumber: Int? = null,
    @SerialName("Album") val album: String? = null,
    @SerialName("AlbumArtist") val albumArtist: String? = null,
    @SerialName("Artists") val artists: List<String> = emptyList(),
    @SerialName("ImageTags") val imageTags: Map<String, String> = emptyMap(),
    @SerialName("UserData") val userData: UserItemDataDto? = null,
    @SerialName("Chapters") val chapters: List<ChapterInfo> = emptyList(),
    @SerialName("MediaSources") val mediaSources: List<MediaSourceInfo> = emptyList(),
    /** Where an ebook's author is: Jellyfin files it as a person rather than as an artist. */
    @SerialName("People") val people: List<BaseItemPerson> = emptyList(),
) {
    val displayTitle: String get() = name ?: "Untitled"

    val displayAuthor: String? get() = albumArtist ?: artists.firstOrNull()

    val primaryImageTag: String? get() = imageTags["Primary"]

    val runTimeMs: Long get() = runTimeTicks?.ticksToMs() ?: 0L

    /**
     * When the book was published, as a sortable instant. Jellyfin writes an unset date as year one, and many audiobooks
     * carry only a year, so the year is the fallback.
     */
    val releaseDateEpochMs: Long?
        get() {
            val parsed = premiereDate
                ?.let { raw -> runCatching { Instant.parse(raw).toEpochMilli() }.getOrNull() }
                ?.takeIf { it > EARLIEST_REAL_RELEASE_MS }
            return parsed ?: productionYear?.takeIf { it > 1000 }?.let { year ->
                LocalDate.of(year, 1, 1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            }
        }

    val isAudioItem: Boolean get() = type == TYPE_AUDIO_BOOK || type == TYPE_AUDIO

    /** The format of an ebook or comic this app can open, or null for anything else, including ebook formats it cannot. */
    val readingFormat: ReadingFormat? get() = if (type == TYPE_BOOK) ReadingFormat.detect(container, path) else null

    val isReadableItem: Boolean get() = readingFormat != null

    /** The file's own name, which is where the play order lives when the tags do not carry it. */
    val fileName: String get() = path?.substringAfterLast('/')?.substringAfterLast('\\') ?: ""

    companion object {
        const val TYPE_AUDIO_BOOK = "AudioBook"
        const val TYPE_AUDIO = "Audio"
        const val TYPE_FOLDER = "Folder"
        const val TYPE_BOOK = "Book"

        /** Jellyfin writes "no date" as year one; anything before this is not a real release date. */
        private val EARLIEST_REAL_RELEASE_MS =
            LocalDate.of(1000, 1, 1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    }
}

@Serializable
data class BaseItemPerson(
    @SerialName("Name") val name: String? = null,
    @SerialName("Type") val type: String? = null,
)

@Serializable
data class UserItemDataDto(
    @SerialName("PlaybackPositionTicks") val playbackPositionTicks: Long = 0,
    @SerialName("PlayedPercentage") val playedPercentage: Double? = null,
    @SerialName("PlayCount") val playCount: Int = 0,
    @SerialName("Played") val played: Boolean = false,
    @SerialName("IsFavorite") val isFavorite: Boolean = false,
    @SerialName("LastPlayedDate") val lastPlayedDate: String? = null,
)

@Serializable
data class UpdateUserItemDataDto(
    @SerialName("PlaybackPositionTicks") val playbackPositionTicks: Long? = null,
    @SerialName("Played") val played: Boolean? = null,
)

@Serializable
data class ChapterInfo(
    @SerialName("StartPositionTicks") val startPositionTicks: Long = 0,
    @SerialName("Name") val name: String? = null,
)

@Serializable
data class MediaSourceInfo(
    @SerialName("Id") val id: String? = null,
    @SerialName("Container") val container: String? = null,
    @SerialName("Size") val size: Long? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
)

@Serializable
data class PlaybackStartInfo(
    @SerialName("ItemId") val itemId: String,
    @SerialName("MediaSourceId") val mediaSourceId: String? = null,
    @SerialName("PlaySessionId") val playSessionId: String,
    @SerialName("PositionTicks") val positionTicks: Long,
    @SerialName("IsPaused") val isPaused: Boolean,
    @SerialName("CanSeek") val canSeek: Boolean = true,
    @SerialName("PlayMethod") val playMethod: String = "DirectPlay",
)

@Serializable
data class PlaybackStopInfo(
    @SerialName("ItemId") val itemId: String,
    @SerialName("MediaSourceId") val mediaSourceId: String? = null,
    @SerialName("PlaySessionId") val playSessionId: String,
    @SerialName("PositionTicks") val positionTicks: Long,
)
