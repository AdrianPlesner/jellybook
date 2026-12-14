package dk.azp.jellybook.data.reading.comic

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ComicArchivesTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun pagesAreOrderedTheWayPeopleNumberThem() {
        val names = listOf("Issue/page10.jpg", "Issue/page2.jpg", "Issue/Page1.png", "cover.jpg")

        assertEquals(listOf("cover.jpg", "Issue/Page1.png", "Issue/page2.jpg", "Issue/page10.jpg"), ComicArchives.readingOrder(names))
    }

    @Test
    fun onlyPicturesArePages() {
        assertTrue(ComicArchives.isPageName("a/01.JPG"))
        assertTrue(ComicArchives.isPageName("02.webp"))
        assertFalse(ComicArchives.isPageName("ComicInfo.xml"))
        assertFalse(ComicArchives.isPageName("__MACOSX/a/._01.jpg"))
        assertFalse(ComicArchives.isPageName("a/.hidden.jpg"))
        assertFalse(ComicArchives.isPageName("folder/"))
    }

    @Test
    fun theFileContentsDecideTheKindNotTheExtension() {
        val zipNamedCbr = zip("renamed.cbr", "01.jpg" to "one")
        val rar = temp.newFile("real.cbz").apply { writeBytes(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)) }
        val junk = temp.newFile("junk.cbz").apply { writeText("not an archive") }

        assertEquals(ComicArchives.Kind.ZIP, ComicArchives.sniff(zipNamedCbr))
        assertEquals(ComicArchives.Kind.RAR, ComicArchives.sniff(rar))
        assertEquals(ComicArchives.Kind.UNKNOWN, ComicArchives.sniff(junk))
    }

    @Test
    fun zipComicServesItsPagesInReadingOrder() {
        val file = zip("issue.cbz", "p10.jpg" to "ten", "ComicInfo.xml" to "<x/>", "p2.jpg" to "two", "p1.jpg" to "one")

        ComicArchives.open(file, temp.newFolder("unpacked")).use { archive ->
            assertEquals(3, archive.pageCount)
            assertEquals(listOf("one", "two", "ten"), (0 until 3).map { archive.openPage(it).readBytes().decodeToString() })
        }
    }

    private fun zip(name: String, vararg entries: Pair<String, String>): File {
        val file = File(temp.root, name)
        ZipOutputStream(file.outputStream()).use { out ->
            for ((entry, content) in entries) {
                out.putNextEntry(ZipEntry(entry))
                out.write(content.toByteArray())
                out.closeEntry()
            }
        }
        return file
    }
}
