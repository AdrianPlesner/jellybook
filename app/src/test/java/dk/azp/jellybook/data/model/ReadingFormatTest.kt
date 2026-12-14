package dk.azp.jellybook.data.model

import dk.azp.jellybook.data.jellyfin.BaseItemDto
import dk.azp.jellybook.data.jellyfin.BaseItemPerson
import dk.azp.jellybook.data.jellyfin.MediaSourceInfo
import dk.azp.jellybook.data.jellyfin.UserItemDataDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingFormatTest {

    @Test
    fun formatComesFromTheContainerOrElseTheFileName() {
        assertEquals(ReadingFormat.EPUB, ReadingFormat.detect("epub", null))
        assertEquals(ReadingFormat.PDF, ReadingFormat.detect(null, "/books/Author/Title.PDF"))
        assertEquals(ReadingFormat.CBR, ReadingFormat.detect(null, "C:\\comics\\Issue 1.cbr"))
        assertEquals(ReadingFormat.CBZ, ReadingFormat.detect("", "/comics/issue.cbz"))
    }

    @Test
    fun unsupportedEbookFormatsAreNotReadable() {
        assertNull(ReadingFormat.detect("mobi", "/books/title.mobi"))
        assertNull(ReadingFormat.detect(null, "/books/no-extension"))
        assertNull(book(path = "/books/title.azw3").readingFormat)
    }

    @Test
    fun onlyBookItemsAreReadable() {
        assertEquals(ReadingFormat.EPUB, book(path = "/books/title.epub").readingFormat)
        assertNull(BaseItemDto(id = "a", type = BaseItemDto.TYPE_AUDIO_BOOK, path = "/books/title.epub").readingFormat)
    }

    @Test
    fun readableBookTakesItsAuthorFromPeopleAndItsProgressFromUserData() {
        val item = book(path = "/comics/issue.cbz").copy(
            people = listOf(BaseItemPerson("Editor Person", "Editor"), BaseItemPerson("Writer Person", "Author")),
            userData = UserItemDataDto(playedPercentage = 42.0),
            mediaSources = listOf(MediaSourceInfo(size = 12_345)),
        )

        val readable = item.toReadableBook()

        assertTrue(readable.isReadable)
        assertEquals("Writer Person", readable.author)
        assertEquals(0.42f, readable.remoteReadFraction ?: 0f, 0.001f)
        assertEquals(12_345L, readable.sizeBytes)
        assertTrue(readable.parts.isEmpty())
        assertEquals(1f, item.copy(userData = UserItemDataDto(played = true)).toReadableBook().remoteReadFraction)
    }

    private fun book(path: String) = BaseItemDto(id = "b", name = "Title", type = BaseItemDto.TYPE_BOOK, path = path)
}
