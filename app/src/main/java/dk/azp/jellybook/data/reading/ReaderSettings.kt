package dk.azp.jellybook.data.reading

import kotlinx.serialization.Serializable

enum class ReaderFont(val label: String) {
    ORIGINAL("Original"),
    SERIF("Serif"),
    SANS("Sans"),
}

enum class ComicMode(val label: String) {
    PAGE("Page"),
    PANEL("Panel by panel"),
    SCROLL("Vertical scroll"),
}

/**
 * How the reader looks and behaves. Shared by every book, since people tune these to their eyes and their bedroom rather
 * than to a title. The defaults are for reading in the dark: a black page, dim warm text and dimmed pictures.
 */
@Serializable
data class ReaderSettings(
    /** Text size as a percentage of the reader's base size. */
    val fontScale: Int = 110,
    val lineHeight: Float = 1.5f,
    val font: ReaderFont = ReaderFont.ORIGINAL,
    /** Side margins in density-independent pixels. */
    val marginDp: Int = 20,
    val textColor: Long = DEFAULT_TEXT_COLOR,
    val backgroundColor: Long = DEFAULT_BACKGROUND_COLOR,
    /** One continuous scroll through the whole book instead of turning pages. */
    val ebookScroll: Boolean = false,
    /** Pictures in ebooks are darkened so a white illustration does not light up the room. */
    val dimImages: Boolean = true,
    val pdfScroll: Boolean = true,
    /** Draws PDF pages in the text and background colours above instead of black on white. */
    val pdfRecolor: Boolean = true,
    val comicMode: ComicMode = ComicMode.PAGE,
    /** Manga order: pages and panels run from right to left. */
    val comicRightToLeft: Boolean = false,
    /** Darkens comic pages; the panel view also blacks out everything but the current panel. */
    val comicDim: Float = 0.3f,
    /** Null follows the system brightness; otherwise a [ReaderBrightness] level from 0 to 1. */
    val brightness: Float? = null,
    val volumeKeysTurnPages: Boolean = true,
    val keepScreenOn: Boolean = true,
) {
    companion object {
        /** A warm, low grey: readable on black without the glare of white text. */
        const val DEFAULT_TEXT_COLOR = 0xFFA89A86
        const val DEFAULT_BACKGROUND_COLOR = 0xFF000000

        const val MIN_FONT_SCALE = 60
        const val MAX_FONT_SCALE = 250
    }
}

/**
 * Maps the reader's brightness slider onto the window. The top of the range drives the screen's own backlight; the bottom
 * keeps the backlight at its minimum and lays a black veil over the content, because the dimmest backlight setting is
 * still too bright in a dark bedroom on most phones.
 */
object ReaderBrightness {

    /** The share of the slider spent below the backlight's minimum. */
    const val VEIL_RANGE = 0.3f

    /** How dark the veil gets at the bottom of the slider; never opaque, so the page stays readable. */
    const val MAX_VEIL_ALPHA = 0.8f

    /** Some devices switch the backlight off at exactly zero, so this is the lowest level ever asked for. */
    const val MIN_WINDOW_BRIGHTNESS = 0.01f

    fun windowBrightness(level: Float): Float {
        val clamped = level.coerceIn(0f, 1f)
        if (clamped <= VEIL_RANGE) return MIN_WINDOW_BRIGHTNESS
        return ((clamped - VEIL_RANGE) / (1f - VEIL_RANGE)).coerceIn(MIN_WINDOW_BRIGHTNESS, 1f)
    }

    fun veilAlpha(level: Float): Float {
        val clamped = level.coerceIn(0f, 1f)
        if (clamped >= VEIL_RANGE) return 0f
        return (VEIL_RANGE - clamped) / VEIL_RANGE * MAX_VEIL_ALPHA
    }
}
