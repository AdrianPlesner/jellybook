package dk.azp.jellybook.data.reading.comic

import com.github.junrar.Archive
import com.github.junrar.exception.RarException
import dk.azp.jellybook.data.NaturalOrder
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile

/** The pages of a comic, in reading order. */
interface ComicArchive : Closeable {
    val pageCount: Int

    fun openPage(index: Int): InputStream
}

/**
 * Opens comic book archives. A CBZ is a zip and is read in place. A CBR is a RAR, which can only be read reliably from
 * start to end (solid archives compress files together), so its pages are unpacked once into a folder and read from
 * there. The extension is not trusted: comics are often renamed, so the first bytes of the file decide.
 */
object ComicArchives {

    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "avif", "heic", "heif")
    private const val MANIFEST = "pages.txt"

    enum class Kind { ZIP, RAR, UNKNOWN }

    fun sniff(file: File): Kind {
        val header = ByteArray(8)
        val read = FileInputStream(file).use { it.read(header) }
        if (read >= 4 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte() && header[2].toInt() == 3 && header[3].toInt() == 4) {
            return Kind.ZIP
        }
        val rar = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07)
        if (read >= 6 && (0 until 6).all { header[it] == rar[it] }) return Kind.RAR
        return Kind.UNKNOWN
    }

    /**
     * Opens [file] for reading; a RAR is unpacked into [unpackDir] first unless an earlier unpack completed. [onProgress]
     * gets the share of pages unpacked so far.
     */
    fun open(file: File, unpackDir: File, onProgress: (Float) -> Unit = {}): ComicArchive = when (sniff(file)) {
        Kind.ZIP -> ZipComic(file)
        Kind.RAR -> FolderComic(unpackRar(file, unpackDir, onProgress))
        Kind.UNKNOWN -> throw IOException("This comic is neither a zip (CBZ) nor a RAR (CBR) archive")
    }

    fun isPageName(name: String): Boolean {
        val normalized = name.replace('\\', '/')
        val fileName = normalized.substringAfterLast('/')
        if (fileName.startsWith('.') || normalized.contains("__MACOSX/")) return false
        return fileName.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS
    }

    /** Page names in reading order: by folder and then file name, read the way people number files. */
    fun readingOrder(names: List<String>): List<String> = names.sortedWith(pageOrder)

    private val pageOrder = Comparator<String> { left, right ->
        NaturalOrder.compare(left.replace('\\', '/').lowercase(), right.replace('\\', '/').lowercase())
    }

    private fun unpackRar(file: File, dir: File, onProgress: (Float) -> Unit): List<File> {
        val manifest = File(dir, MANIFEST)
        if (manifest.isFile) {
            val pages = manifest.readLines().filter { it.isNotBlank() }.map { File(dir, it) }
            if (pages.isNotEmpty() && pages.all { it.isFile }) return pages
        }
        dir.deleteRecursively()
        if (!dir.mkdirs()) throw IOException("Could not unpack the comic")
        try {
            Archive(file).use { archive ->
                if (archive.isEncrypted) throw IOException("This comic is password protected")
                val headers = archive.fileHeaders.filter { !it.isDirectory && isPageName(it.fileName) }
                if (headers.isEmpty()) throw IOException("The comic holds no pictures")
                // Unpacked in archive order, which a solid archive needs, and named by reading order.
                val ranked = headers.indices.sortedWith { left, right -> pageOrder.compare(headers[left].fileName, headers[right].fileName) }
                val positionOf = IntArray(headers.size).also { positions -> ranked.forEachIndexed { rank, index -> positions[index] = rank } }
                val written = arrayOfNulls<String>(headers.size)
                headers.forEachIndexed { done, header ->
                    val position = positionOf[done]
                    val extension = header.fileName.substringAfterLast('.').lowercase()
                    val name = String.format("%05d.%s", position, extension)
                    File(dir, name).outputStream().use { output -> archive.extractFile(header, output) }
                    written[position] = name
                    onProgress((done + 1f) / headers.size)
                }
                manifest.writeText(written.filterNotNull().joinToString("\n"))
                return written.filterNotNull().map { File(dir, it) }
            }
        } catch (e: RarException) {
            dir.deleteRecursively()
            throw IOException("Could not unpack this comic: ${e.message}", e)
        } catch (e: IOException) {
            dir.deleteRecursively()
            throw e
        }
    }
}

private class ZipComic(file: File) : ComicArchive {

    private val zip = ZipFile(file)
    private val pages = ComicArchives.readingOrder(
        zip.entries().asSequence().filter { !it.isDirectory && ComicArchives.isPageName(it.name) }.map { it.name }.toList(),
    ).also { if (it.isEmpty()) zip.close() }

    init {
        if (pages.isEmpty()) throw IOException("The comic holds no pictures")
    }

    override val pageCount: Int get() = pages.size

    override fun openPage(index: Int): InputStream = zip.getInputStream(zip.getEntry(pages[index]))

    override fun close() = zip.close()
}

private class FolderComic(private val pages: List<File>) : ComicArchive {

    override val pageCount: Int get() = pages.size

    override fun openPage(index: Int): InputStream = pages[index].inputStream()

    override fun close() = Unit
}
