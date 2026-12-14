package dk.azp.jellybook.data.model

/** A book that is read rather than listened to, by the kind of file that holds it. */
enum class ReadingFormat(val label: String, val extension: String) {
    EPUB("EPUB", "epub"),
    PDF("PDF", "pdf"),
    CBZ("Comic", "cbz"),
    CBR("Comic", "cbr"),
    ;

    val isComic: Boolean get() = this == CBZ || this == CBR

    companion object {

        /** The format of a file, read from the container Jellyfin reports or else from the file name. */
        fun detect(container: String?, path: String?): ReadingFormat? {
            fromExtension(container)?.let { return it }
            val name = path?.substringAfterLast('/')?.substringAfterLast('\\') ?: return null
            if (!name.contains('.')) return null
            return fromExtension(name.substringAfterLast('.'))
        }

        fun fromExtension(extension: String?): ReadingFormat? {
            val normalized = extension?.trim()?.lowercase()?.removePrefix(".") ?: return null
            return entries.firstOrNull { it.extension == normalized }
        }

        fun fromName(name: String?): ReadingFormat? = entries.firstOrNull { it.name == name }
    }
}
