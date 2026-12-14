package dk.azp.jellybook.data.reading.comic

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A panel of a comic page, as fractions of the page's width and height. */
data class PanelRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    companion object {
        val WHOLE_PAGE = PanelRect(0f, 0f, 1f, 1f)
    }
}

/**
 * Finds the panels of a comic page and puts them in reading order, for showing a page one panel at a time.
 *
 * Panels are separated by gutters: strips of plain paper, usually white, sometimes black, running from one side of a
 * block of panels to the other. The page is cut recursively along such strips, rows first and then columns within a row
 * (an "XY cut"). That order is the reading order: top to bottom, and left to right within a row, or right to left for
 * manga. A layout the cuts cannot separate, such as panels that overlap or art that bleeds across a gutter, simply stays
 * together as one larger panel, which is still readable.
 *
 * Works on a small greyscale copy of the page; a few hundred pixels across is plenty.
 */
object PanelDetector {

    /** How far a pixel's brightness may stray from the paper's and still count as paper. */
    private const val INK_THRESHOLD = 48

    /** A gutter may carry this share of ink, for specks, scanning noise and the odd balloon tail. */
    private const val GUTTER_NOISE = 0.01f

    /** Narrower strips than this share of the page are gaps between letters or lines, not gutters. */
    private const val MIN_GUTTER = 0.006f

    /** Panels smaller than this share of the page are page numbers, logos or noise. */
    private const val MIN_PANEL_AREA = 0.012f
    private const val MIN_PANEL_SIDE = 0.04f

    /** Panels get a little of the surrounding gutter back, so their borders are not cut off. */
    private const val PADDING = 0.008f

    /**
     * Returns the panels of a page whose brightness values (0..255, row by row) are in [luma]. A page that cannot be
     * divided comes back as a single panel covering the whole page.
     */
    fun detect(luma: IntArray, width: Int, height: Int, rightToLeft: Boolean = false): List<PanelRect> {
        require(luma.size >= width * height) { "Expected ${width * height} pixels, got ${luma.size}" }
        if (width < 8 || height < 8) return listOf(PanelRect.WHOLE_PAGE)
        val paper = paperBrightness(luma, width, height)
        val ink = BooleanArray(width * height) { abs(luma[it] - paper) > INK_THRESHOLD }
        val page = Page(ink, width, height)
        val boxes = page.cut(Box(0, 0, width, height), rightToLeft)
        val panels = boxes
            .filter { box ->
                box.area >= MIN_PANEL_AREA * width * height &&
                        box.width >= MIN_PANEL_SIDE * width &&
                        box.height >= MIN_PANEL_SIDE * height
            }
            .map { box ->
                val padX = PADDING * width
                val padY = PADDING * height
                PanelRect(
                    left = (max(0f, box.left - padX) / width),
                    top = (max(0f, box.top - padY) / height),
                    right = (min(width.toFloat(), box.right + padX) / width),
                    bottom = (min(height.toFloat(), box.bottom + padY) / height),
                )
            }
        return if (panels.size < 2) listOf(PanelRect.WHOLE_PAGE) else panels
    }

    /**
     * The paper's brightness, taken as the median of the page's outer frame, where there is the most margin and gutter.
     */
    internal fun paperBrightness(luma: IntArray, width: Int, height: Int): Int {
        val histogram = IntArray(256)
        val band = max(1, min(width, height) / 50)
        var count = 0
        for (y in 0 until height) {
            val inRowBand = y < band || y >= height - band
            for (x in 0 until width) {
                if (inRowBand || x < band || x >= width - band) {
                    histogram[luma[y * width + x].coerceIn(0, 255)]++
                    count++
                }
            }
        }
        var seen = 0
        for (value in 0..255) {
            seen += histogram[value]
            if (seen * 2 >= count) return value
        }
        return 255
    }

    private data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
        val area: Long get() = width.toLong() * height
    }

    private class Page(private val ink: BooleanArray, private val width: Int, private val height: Int) {

        private val minGapX = max(2, (MIN_GUTTER * width).toInt())
        private val minGapY = max(2, (MIN_GUTTER * height).toInt())

        fun cut(box: Box, rightToLeft: Boolean, depth: Int = 0): List<Box> {
            val trimmed = trim(box) ?: return emptyList()
            if (depth > MAX_DEPTH) return listOf(trimmed)
            val rows = split(trimmed, horizontal = true)
            if (rows.size > 1) return rows.flatMap { cut(it, rightToLeft, depth + 1) }
            val columns = split(trimmed, horizontal = false)
            if (columns.size > 1) {
                val ordered = if (rightToLeft) columns.reversed() else columns
                return ordered.flatMap { cut(it, rightToLeft, depth + 1) }
            }
            return listOf(trimmed)
        }

        /** The smallest box around the ink inside [box], or null when it holds none. */
        private fun trim(box: Box): Box? {
            var top = box.top
            while (top < box.bottom && rowInk(top, box.left, box.right) == 0) top++
            if (top == box.bottom) return null
            var bottom = box.bottom
            while (bottom > top && rowInk(bottom - 1, box.left, box.right) == 0) bottom--
            var left = box.left
            while (left < box.right && columnInk(left, top, bottom) == 0) left++
            var right = box.right
            while (right > left && columnInk(right - 1, top, bottom) == 0) right--
            return Box(left, top, right, bottom)
        }

        /** Splits [box] along every gutter crossing it from side to side; one element means no gutter was found. */
        private fun split(box: Box, horizontal: Boolean): List<Box> {
            val start = if (horizontal) box.top else box.left
            val end = if (horizontal) box.bottom else box.right
            val span = if (horizontal) box.width else box.height
            val minGap = if (horizontal) minGapY else minGapX
            val allowed = max(1, (span * GUTTER_NOISE).toInt())
            val pieces = mutableListOf<Box>()
            var segmentStart = start
            var gapStart = -1
            for (line in start until end) {
                val inkCount = if (horizontal) rowInk(line, box.left, box.right) else columnInk(line, box.top, box.bottom)
                if (inkCount <= allowed) {
                    if (gapStart < 0) gapStart = line
                } else {
                    if (gapStart >= 0 && line - gapStart >= minGap && gapStart > segmentStart) {
                        pieces += piece(box, segmentStart, gapStart, horizontal)
                        segmentStart = line
                    }
                    gapStart = -1
                }
            }
            pieces += piece(box, segmentStart, end, horizontal)
            return pieces
        }

        private fun piece(box: Box, from: Int, to: Int, horizontal: Boolean): Box =
            if (horizontal) Box(box.left, from, box.right, to) else Box(from, box.top, to, box.bottom)

        private fun rowInk(y: Int, from: Int, to: Int): Int {
            var count = 0
            val offset = y * width
            for (x in from until to) if (ink[offset + x]) count++
            return count
        }

        private fun columnInk(x: Int, from: Int, to: Int): Int {
            var count = 0
            for (y in from until to) if (ink[y * width + x]) count++
            return count
        }

        private companion object {
            const val MAX_DEPTH = 8
        }
    }
}
