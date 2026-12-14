package dk.azp.jellybook.data.reading.epub

import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node

/** One document in the book's reading order, by its path inside the archive. */
data class SpineItem(val index: Int, val path: String, val mediaType: String, val sizeBytes: Long)

/** One line of the table of contents. [spineIndex] is null when it points outside the reading order. */
data class TocEntry(val title: String, val path: String, val fragment: String?, val depth: Int, val spineIndex: Int?)

/**
 * An EPUB opened for reading: the reading order, the table of contents and access to every file inside, which the reader's
 * web view loads through [open]. Covers EPUB 2 (NCX) and EPUB 3 (navigation document).
 */
class EpubPublication private constructor(
    private val zip: ZipFile,
    val title: String?,
    val spine: List<SpineItem>,
    val toc: List<TocEntry>,
    private val mediaTypes: Map<String, String>,
) : Closeable {

    private val entriesByLowerName: Map<String, ZipEntry> by lazy {
        zip.entries().asSequence().associateBy { it.name.lowercase() }
    }

    /** Positions of each chapter on a 0..1 scale of the whole book, weighted by how much text it holds. */
    val weights: ChapterWeights = ChapterWeights(spine.map { it.sizeBytes })

    fun spineIndexOf(path: String): Int? = spine.firstOrNull { it.path == path }?.index

    fun mediaType(path: String): String = mediaTypes[path] ?: guessMediaType(path)

    /** The bytes of a file inside the archive, or null when there is no such file. */
    fun open(path: String): InputStream? {
        val entry = zip.getEntry(path) ?: entriesByLowerName[path.lowercase()] ?: return null
        if (entry.isDirectory) return null
        return zip.getInputStream(entry)
    }

    override fun close() = zip.close()

    companion object {

        fun open(file: File): EpubPublication {
            val zip = ZipFile(file)
            try {
                return parse(zip)
            } catch (e: Exception) {
                zip.close()
                throw if (e is IOException) e else IOException("Not a readable EPUB: ${e.message}", e)
            }
        }

        private fun parse(zip: ZipFile): EpubPublication {
            val containerXml = zip.readText("META-INF/container.xml") ?: throw IOException("No META-INF/container.xml")
            val opfPath = parseXml(containerXml).elements("rootfile")
                .mapNotNull { it.getAttribute("full-path").takeIf(String::isNotBlank) }
                .firstOrNull() ?: throw IOException("container.xml names no package document")
            val opfXml = zip.readText(opfPath) ?: throw IOException("Missing package document $opfPath")
            val opf = parseXml(opfXml)

            data class ManifestItem(val id: String, val path: String, val mediaType: String, val properties: String)

            val manifest = opf.elements("item").mapNotNull { item ->
                val href = item.getAttribute("href").takeIf(String::isNotBlank) ?: return@mapNotNull null
                ManifestItem(
                    id = item.getAttribute("id"),
                    path = EpubPaths.resolve(opfPath, href),
                    mediaType = item.getAttribute("media-type"),
                    properties = item.getAttribute("properties"),
                )
            }
            val byId = manifest.associateBy { it.id }
            val spineElement = opf.elements("spine").firstOrNull()
            val itemRefs = opf.elements("itemref")
            val linear = itemRefs.filter { it.getAttribute("linear") != "no" }.ifEmpty { itemRefs }
            val spine = linear.mapNotNull { byId[it.getAttribute("idref")] }
                .filter { it.mediaType.contains("html") || it.mediaType.contains("xml") || it.path.endsWith("htm", ignoreCase = true) }
                .distinctBy { it.path }
                .mapIndexed { index, item ->
                    val size = zip.getEntry(item.path)?.size?.takeIf { it > 0 } ?: 1L
                    SpineItem(index, item.path, item.mediaType.ifBlank { "application/xhtml+xml" }, size)
                }
            if (spine.isEmpty()) throw IOException("The book has an empty reading order")
            val spineIndexByPath = spine.associate { it.path to it.index }

            val title = opf.elements("title").firstOrNull()?.textContent?.trim()?.takeIf { it.isNotEmpty() }

            val navItem = manifest.firstOrNull { it.properties.split(' ').contains("nav") }
            val ncxItem = spineElement?.getAttribute("toc")?.takeIf(String::isNotBlank)?.let { byId[it] }
                ?: manifest.firstOrNull { it.mediaType == "application/x-dtbncx+xml" }
            val toc = navItem?.let { item -> runCatching { zip.readText(item.path)?.let { parseNav(it, item.path) } }.getOrNull() }
                ?.takeIf { it.isNotEmpty() }
                ?: ncxItem?.let { item -> runCatching { zip.readText(item.path)?.let { parseNcx(it, item.path) } }.getOrNull() }
                ?: emptyList()

            return EpubPublication(
                zip = zip,
                title = title,
                spine = spine,
                toc = toc.map { it.copy(spineIndex = spineIndexByPath[it.path]) },
                mediaTypes = manifest.associate { it.path to it.mediaType },
            )
        }

        /** EPUB 3: the `toc` nav of the navigation document, an ordered list nested once per level. */
        private fun parseNav(xml: String, navPath: String): List<TocEntry> {
            val document = parseXml(xml)
            val navs = document.elements("nav")
            val tocNav = navs.firstOrNull { nav ->
                (0 until nav.attributes.length).any { i ->
                    val attribute = nav.attributes.item(i)
                    attribute.localNameOrName() == "type" && attribute.nodeValue.split(' ').contains("toc")
                }
            } ?: navs.firstOrNull() ?: return emptyList()
            val list = tocNav.childElements().firstOrNull { it.localNameOrName() == "ol" } ?: return emptyList()
            val entries = mutableListOf<TocEntry>()
            fun walk(ol: Element, depth: Int) {
                for (li in ol.childElements().filter { it.localNameOrName() == "li" }) {
                    val label = li.childElements().firstOrNull { it.localNameOrName() == "a" || it.localNameOrName() == "span" }
                    val href = label?.takeIf { it.localNameOrName() == "a" }?.getAttribute("href")
                    val text = label?.textContent?.collapseWhitespace().orEmpty()
                    if (!href.isNullOrBlank() && text.isNotEmpty()) {
                        entries += TocEntry(text, EpubPaths.resolve(navPath, href), EpubPaths.fragment(href), depth, null)
                    }
                    li.childElements().firstOrNull { it.localNameOrName() == "ol" }?.let { walk(it, depth + 1) }
                }
            }
            walk(list, 0)
            return entries
        }

        /** EPUB 2: nested navPoints in the NCX. */
        private fun parseNcx(xml: String, ncxPath: String): List<TocEntry> {
            val document = parseXml(xml)
            val navMap = document.elements("navMap").firstOrNull() ?: return emptyList()
            val entries = mutableListOf<TocEntry>()
            fun walk(parent: Element, depth: Int) {
                for (point in parent.childElements().filter { it.localNameOrName() == "navPoint" }) {
                    val text = point.childElements().firstOrNull { it.localNameOrName() == "navLabel" }?.textContent?.collapseWhitespace().orEmpty()
                    val src = point.childElements().firstOrNull { it.localNameOrName() == "content" }?.getAttribute("src")
                    if (!src.isNullOrBlank() && text.isNotEmpty()) {
                        entries += TocEntry(text, EpubPaths.resolve(ncxPath, src), EpubPaths.fragment(src), depth, null)
                    }
                    walk(point, depth + 1)
                }
            }
            walk(navMap, 0)
            return entries
        }

        private fun ZipFile.readText(path: String): String? {
            val entry = getEntry(path) ?: entries().asSequence().firstOrNull { it.name.equals(path, ignoreCase = true) } ?: return null
            return getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
        }

        /**
         * Parses package and navigation documents. Doctype declarations are dropped before parsing, so no external
         * entity or DTD is ever fetched, and the HTML entities navigation documents tend to use are turned into
         * characters an XML parser knows.
         */
        internal fun parseXml(xml: String): Document {
            val cleaned = xml
                .replace(DOCTYPE, "")
                .replace("&nbsp;", "&#160;")
                .replace("&mdash;", "&#8212;")
                .replace("&ndash;", "&#8211;")
                .replace("&hellip;", "&#8230;")
                .replace("&rsquo;", "&#8217;")
                .replace("&lsquo;", "&#8216;")
                .replace("&rdquo;", "&#8221;")
                .replace("&ldquo;", "&#8220;")
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isExpandEntityReferences = false
                runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            }
            return factory.newDocumentBuilder().parse(ByteArrayInputStream(cleaned.toByteArray(Charsets.UTF_8)))
        }

        private val DOCTYPE = Regex("<!DOCTYPE[^>\\[]*(\\[[^]]*])?>", RegexOption.IGNORE_CASE)

        private fun guessMediaType(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
            "xhtml", "xht" -> "application/xhtml+xml"
            "html", "htm" -> "text/html"
            "css" -> "text/css"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "svg" -> "image/svg+xml"
            "ttf" -> "font/ttf"
            "otf" -> "font/otf"
            "woff" -> "font/woff"
            "woff2" -> "font/woff2"
            "js" -> "text/javascript"
            else -> "application/octet-stream"
        }
    }
}

/** Maps between a spot in one chapter and how far through the whole book it is. */
class ChapterWeights(sizes: List<Long>) {

    private val sizes = sizes.map { it.coerceAtLeast(1L).toDouble() }
    private val starts = this.sizes.runningFold(0.0) { acc, size -> acc + size }
    private val total = starts.last().coerceAtLeast(1.0)

    fun totalProgression(chapterIndex: Int, progressionInChapter: Float): Float {
        val index = chapterIndex.coerceIn(0, sizes.lastIndex.coerceAtLeast(0))
        if (sizes.isEmpty()) return 0f
        return ((starts[index] + sizes[index] * progressionInChapter.coerceIn(0f, 1f)) / total).toFloat().coerceIn(0f, 1f)
    }

    /** The chapter and the offset inside it that lie [progression] of the way through the book. */
    fun locate(progression: Float): Pair<Int, Float> {
        if (sizes.isEmpty()) return 0 to 0f
        val target = progression.coerceIn(0f, 1f) * total
        val index = (sizes.indices).lastOrNull { starts[it] <= target } ?: 0
        val within = ((target - starts[index]) / sizes[index]).toFloat().coerceIn(0f, 1f)
        return index to within
    }

    fun chapterStart(index: Int): Float = (starts[index.coerceIn(0, sizes.size)] / total).toFloat()
}

/** Path arithmetic for files inside the archive, which EPUB links name relative to the document that links them. */
object EpubPaths {

    /** Resolves [href] against the archive path of [basePath], dropping any fragment or query and decoding escapes. */
    fun resolve(basePath: String, href: String): String {
        val target = href.substringBefore('#').substringBefore('?')
        val decoded = runCatching { URLDecoder.decode(target.replace("+", "%2B"), "UTF-8") }.getOrDefault(target)
        if (decoded.isEmpty()) return basePath
        val baseDir = basePath.substringBeforeLast('/', "")
        val combined = if (decoded.startsWith('/')) decoded.trimStart('/') else if (baseDir.isEmpty()) decoded else "$baseDir/$decoded"
        val parts = ArrayDeque<String>()
        for (segment in combined.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> parts.removeLastOrNull()
                else -> parts.addLast(segment)
            }
        }
        return parts.joinToString("/")
    }

    fun fragment(href: String): String? = href.substringAfter('#', "").takeIf { it.isNotEmpty() }
}

private fun Node.localNameOrName(): String = localName ?: nodeName.substringAfter(':')

private fun Element.childElements(): List<Element> {
    val result = mutableListOf<Element>()
    var child = firstChild
    while (child != null) {
        if (child is Element) result += child
        child = child.nextSibling
    }
    return result
}

/** Every element with this local name, in document order, whatever namespace prefix the file used. */
private fun Document.elements(localName: String): List<Element> {
    val result = mutableListOf<Element>()
    fun walk(node: Node) {
        var child = node.firstChild
        while (child != null) {
            if (child is Element) {
                if (child.localNameOrName() == localName) result += child
                walk(child)
            }
            child = child.nextSibling
        }
    }
    walk(this)
    return result
}

private fun String.collapseWhitespace(): String = trim().replace(Regex("\\s+"), " ")
