package dk.azp.jellybook.data.reading.epub

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpubPublicationTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun readsTheReadingOrderAndTheEpub3Contents() {
        val file = epub(
            "OEBPS/content.opf" to opf(nav = true),
            "OEBPS/nav.xhtml" to """
                <!DOCTYPE html>
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body>
                <nav epub:type="landmarks"><ol><li><a href="text/one.xhtml">Start</a></li></ol></nav>
                <nav epub:type="toc"><ol>
                  <li><a href="text/one.xhtml">One&nbsp;</a></li>
                  <li><span>Part two</span><ol><li><a href="text/Two%20b.xhtml#middle">Two</a></li></ol></li>
                </ol></nav>
                </body></html>
            """.trimIndent(),
            "OEBPS/text/one.xhtml" to "<html><body><p>One</p></body></html>",
            "OEBPS/text/Two b.xhtml" to "<html><body><p>Two</p><p>more text</p></body></html>",
            "OEBPS/text/notes.xhtml" to "<html><body><p>Notes</p></body></html>",
        )

        EpubPublication.open(file).use { book ->
            assertEquals("A Title", book.title)
            assertEquals(listOf("OEBPS/text/one.xhtml", "OEBPS/text/Two b.xhtml"), book.spine.map { it.path })
            assertEquals(listOf("One", "Two"), book.toc.map { it.title })
            assertEquals(listOf(0, 1), book.toc.map { it.spineIndex })
            assertEquals(listOf(0, 1), book.toc.map { it.depth })
            assertEquals("middle", book.toc[1].fragment)
            assertEquals("<html><body><p>One</p></body></html>", book.open("OEBPS/text/one.xhtml")?.readBytes()?.decodeToString())
            assertNull(book.open("OEBPS/missing.xhtml"))
            assertEquals("text/css", book.mediaType("OEBPS/style.css"))
        }
    }

    @Test
    fun fallsBackToTheEpub2Ncx() {
        val file = epub(
            "OEBPS/content.opf" to opf(nav = false),
            "OEBPS/toc.ncx" to """
                <?xml version="1.0"?>
                <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><navMap>
                  <navPoint id="a"><navLabel><text>First</text></navLabel><content src="text/one.xhtml"/>
                    <navPoint id="b"><navLabel><text>Inner</text></navLabel><content src="text/Two%20b.xhtml"/></navPoint>
                  </navPoint>
                </navMap></ncx>
            """.trimIndent(),
            "OEBPS/text/one.xhtml" to "<html><body/></html>",
            "OEBPS/text/Two b.xhtml" to "<html><body/></html>",
        )

        EpubPublication.open(file).use { book ->
            assertEquals(listOf("First", "Inner"), book.toc.map { it.title })
            assertEquals(listOf(0, 1), book.toc.map { it.depth })
            assertEquals(listOf(0, 1), book.toc.map { it.spineIndex })
        }
    }

    @Test
    fun pathsResolveAgainstTheLinkingDocument() {
        assertEquals("OEBPS/images/a.jpg", EpubPaths.resolve("OEBPS/text/ch1.xhtml", "../images/a.jpg"))
        assertEquals("OEBPS/text/ch 2.xhtml", EpubPaths.resolve("OEBPS/text/ch1.xhtml", "ch%202.xhtml#frag"))
        assertEquals("cover.xhtml", EpubPaths.resolve("content.opf", "cover.xhtml"))
        assertEquals("OEBPS/text/ch1.xhtml", EpubPaths.resolve("OEBPS/text/ch1.xhtml", "#note"))
        assertEquals("a+b.xhtml", EpubPaths.resolve("x.opf", "a+b.xhtml"))
        assertEquals("note", EpubPaths.fragment("ch1.xhtml#note"))
        assertNull(EpubPaths.fragment("ch1.xhtml"))
    }

    @Test
    fun progressionIsWeightedByChapterLength() {
        val weights = ChapterWeights(listOf(100, 300, 100))

        assertEquals(0f, weights.totalProgression(0, 0f), 0.0001f)
        assertEquals(0.2f, weights.totalProgression(1, 0f), 0.0001f)
        assertEquals(0.5f, weights.totalProgression(1, 0.5f), 0.0001f)
        assertEquals(1f, weights.totalProgression(2, 1f), 0.0001f)
        assertEquals(1 to 0.5f, weights.locate(0.5f))
        assertEquals(2, weights.locate(1f).first)
        assertEquals(0 to 0f, weights.locate(0f))
    }

    private fun opf(nav: Boolean): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
          <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title> A Title </dc:title></metadata>
          <manifest>
            ${if (nav) """<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""" else ""}
            <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
            <item id="one" href="text/one.xhtml" media-type="application/xhtml+xml"/>
            <item id="two" href="text/Two%20b.xhtml" media-type="application/xhtml+xml"/>
            <item id="notes" href="text/notes.xhtml" media-type="application/xhtml+xml"/>
            <item id="css" href="style.css" media-type="text/css"/>
          </manifest>
          <spine toc="ncx">
            <itemref idref="one"/>
            <itemref idref="two"/>
            <itemref idref="notes" linear="no"/>
          </spine>
        </package>
    """.trimIndent()

    private fun epub(vararg files: Pair<String, String>): File {
        val file = File(temp.root, "book.epub")
        ZipOutputStream(file.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("mimetype"))
            out.write("application/epub+zip".toByteArray())
            out.closeEntry()
            out.putNextEntry(ZipEntry("META-INF/container.xml"))
            out.write(
                """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                   <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
                    .toByteArray(),
            )
            out.closeEntry()
            for ((name, content) in files) {
                out.putNextEntry(ZipEntry(name))
                out.write(content.toByteArray())
                out.closeEntry()
            }
        }
        return file
    }
}
