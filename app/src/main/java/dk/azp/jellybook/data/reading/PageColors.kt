package dk.azp.jellybook.data.reading

/**
 * Colour matrices for pages that are pictures (PDF pages, comic pages), in the 4x5 row-major layout Android's colour
 * matrix filters use, with offsets in 0..255.
 */
object PageColors {

    /**
     * Repaints a page in the reader's own colours: white paper becomes [backgroundArgb], black ink becomes [textArgb], and
     * everything between is blended by its brightness. A text page then reads like the ebook theme instead of a white
     * rectangle; pictures turn into a two-tone version of themselves.
     */
    fun recolor(textArgb: Long, backgroundArgb: Long): FloatArray {
        val text = channels(textArgb)
        val background = channels(backgroundArgb)
        val matrix = FloatArray(MATRIX_SIZE)
        for (row in 0 until 3) {
            val k = (background[row] - text[row]) / 255f
            matrix[row * 5 + 0] = k * LUMA_R
            matrix[row * 5 + 1] = k * LUMA_G
            matrix[row * 5 + 2] = k * LUMA_B
            matrix[row * 5 + 4] = text[row]
        }
        matrix[18] = 1f
        return matrix
    }

    /** Darkens a page by [amount] (0 leaves it alone, 1 is black) without changing its colours. */
    fun dim(amount: Float): FloatArray {
        val keep = 1f - amount.coerceIn(0f, 1f)
        return floatArrayOf(
            keep, 0f, 0f, 0f, 0f,
            0f, keep, 0f, 0f, 0f,
            0f, 0f, keep, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )
    }

    /** Applies a matrix to one opaque colour; used by tests and to pick the colour of gaps between pages. */
    fun apply(matrix: FloatArray, argb: Long): Long {
        val input = channels(argb)
        val out = IntArray(3) { row ->
            val value = matrix[row * 5] * input[0] + matrix[row * 5 + 1] * input[1] + matrix[row * 5 + 2] * input[2] + matrix[row * 5 + 4]
            value.toInt().coerceIn(0, 255)
        }
        return 0xFF000000L or (out[0].toLong() shl 16) or (out[1].toLong() shl 8) or out[2].toLong()
    }

    private fun channels(argb: Long): FloatArray = floatArrayOf(
        ((argb shr 16) and 0xFF).toFloat(),
        ((argb shr 8) and 0xFF).toFloat(),
        (argb and 0xFF).toFloat(),
    )

    private const val MATRIX_SIZE = 20
    private const val LUMA_R = 0.299f
    private const val LUMA_G = 0.587f
    private const val LUMA_B = 0.114f
}
