package dk.azp.jellybook.ui.library

import dk.azp.jellybook.data.downloads.DownloadInfo
import dk.azp.jellybook.data.downloads.DownloadStatus
import dk.azp.jellybook.data.local.BookList
import dk.azp.jellybook.data.model.Book
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySelectionTest {

    @Test
    fun nothingSelectedIsNoSelection() {
        val summary = summarize(emptyList(), lists = emptyList())

        assertFalse(summary.isActive)
        assertEquals(0, summary.count)
    }

    @Test
    fun downloadIsOfferedWhileAnyBookLacksAnOfflineCopy() {
        val downloaded = entry("A", download = DownloadStatus.COMPLETED)
        val missing = entry("B")

        assertTrue(summarize(listOf(downloaded, missing), emptyList()).canDownload)
        assertFalse(summarize(listOf(downloaded), emptyList()).canDownload)
    }

    @Test
    fun aFailedDownloadCanBeRetriedOrRemoved() {
        val summary = summarize(listOf(entry("A", download = DownloadStatus.FAILED)), emptyList())

        assertTrue(summary.canDownload)
        assertTrue(summary.canRemoveDownload)
    }

    @Test
    fun removingIsOnlyOfferedWhenSomethingIsOnTheDevice() {
        assertFalse(summarize(listOf(entry("A"), entry("B")), emptyList()).canRemoveDownload)
        assertTrue(summarize(listOf(entry("A"), entry("B", download = DownloadStatus.WAITING_FOR_WIFI)), emptyList()).canRemoveDownload)
    }

    @Test
    fun markingFollowsWhereTheBooksStand() {
        val untouched = entry("Untouched")
        val started = entry("Started", progress = 0.4f)
        val finished = entry("Finished", progress = 1f, finished = true)

        val onlyUntouched = summarize(listOf(untouched), emptyList())
        assertTrue(onlyUntouched.canMarkFinished)
        assertFalse(onlyUntouched.canMarkUnstarted)

        val onlyFinished = summarize(listOf(finished), emptyList())
        assertFalse(onlyFinished.canMarkFinished)
        assertTrue(onlyFinished.canMarkUnstarted)

        val mixed = summarize(listOf(untouched, started, finished), emptyList())
        assertTrue(mixed.canMarkFinished)
        assertTrue(mixed.canMarkUnstarted)
    }

    @Test
    fun countsHowManySelectedBooksEachListHolds() {
        val lists = listOf(
            list("all", "A", "B", "Other"),
            list("some", "B"),
            list("none", "Other"),
        )

        val summary = summarize(listOf(entry("A"), entry("B")), lists)

        assertEquals(mapOf("all" to 2, "some" to 1), summary.inLists)
    }

    @Test
    fun countsReadInEnglish() {
        assertEquals("1 book", bookCount(1))
        assertEquals("3 books", bookCount(3))
    }

    private fun list(id: String, vararg bookIds: String) = BookList(id = id, name = id, bookIds = bookIds.toList(), updatedAtEpochMs = 0)

    private fun entry(id: String, progress: Float = 0f, finished: Boolean = false, download: DownloadStatus? = null) = LibraryEntry(
        book = Book(
            id = id,
            title = id,
            author = null,
            overview = null,
            imageItemId = id,
            imageTag = null,
            productionYear = null,
            releaseDateEpochMs = null,
            parts = emptyList(),
            serverChapters = emptyList(),
            isOfflineCopy = false,
        ),
        positionMs = 0,
        progressFraction = progress,
        isFinished = finished,
        lastPlayedEpochMs = null,
        download = download?.let { DownloadInfo(id, it, 0f, 0L) },
    )
}
