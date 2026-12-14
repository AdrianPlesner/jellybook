package dk.azp.jellybook.ui.reader.comic

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Log
import android.util.LruCache
import dk.azp.jellybook.data.reading.comic.ComicArchive
import dk.azp.jellybook.data.reading.comic.PanelDetector
import dk.azp.jellybook.data.reading.comic.PanelRect
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Decodes the pages of an open comic at the size the screen needs, keeps the last few around, and finds each page's
 * panels for the panel-by-panel view.
 */
class ComicPages(private val archive: ComicArchive) : Closeable {

    @Suppress("OPT_IN_USAGE")
    private val dispatcher = Dispatchers.IO.limitedParallelism(2)
    private val bitmaps = object : LruCache<String, Bitmap>(cacheBytes()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val aspects = ConcurrentHashMap<Int, Float>()
    private val panels = ConcurrentHashMap<String, List<PanelRect>>()

    @Volatile
    private var closed = false

    val pageCount: Int get() = archive.pageCount

    /** A page scaled to fit within [maxWidth] by [maxHeight], or null if it cannot be decoded. */
    suspend fun page(index: Int, maxWidth: Int, maxHeight: Int): Bitmap? {
        if (index !in 0 until pageCount || maxWidth <= 0 || maxHeight <= 0) return null
        val key = "$index:$maxWidth:$maxHeight"
        bitmaps.get(key)?.let { return it }
        return withContext(dispatcher) {
            if (closed) return@withContext null
            bitmaps.get(key) ?: decode(index, maxWidth, maxHeight)?.also { bitmaps.put(key, it) }
        }
    }

    /** Height over width of a page, read from the image header without decoding it. */
    suspend fun aspect(index: Int): Float {
        aspects[index]?.let { return it }
        return withContext(dispatcher) {
            val bounds = bounds(index)
            val ratio = if (bounds != null && bounds.first > 0) bounds.second.toFloat() / bounds.first else DEFAULT_ASPECT
            aspects[index] = ratio
            ratio
        }
    }

    /** The panels of a page in reading order; the whole page when it cannot be divided. */
    suspend fun panels(index: Int, rightToLeft: Boolean): List<PanelRect> {
        val key = "$index:$rightToLeft"
        panels[key]?.let { return it }
        return withContext(Dispatchers.Default) {
            val found = runCatching { detectPanels(index, rightToLeft) }
                .onFailure { Log.w(TAG, "Panel detection failed on page $index", it) }
                .getOrNull() ?: listOf(PanelRect.WHOLE_PAGE)
            panels[key] = found
            found
        }
    }

    private suspend fun detectPanels(index: Int, rightToLeft: Boolean): List<PanelRect> {
        val small = page(index, DETECTION_SIZE, DETECTION_SIZE) ?: return listOf(PanelRect.WHOLE_PAGE)
        val scale = DETECTION_SIZE.toFloat() / max(small.width, small.height)
        val width = max(1, (small.width * scale).roundToInt())
        val height = max(1, (small.height * scale).roundToInt())
        val scaled = if (width == small.width && height == small.height) small else Bitmap.createScaledBitmap(small, width, height, true)
        val pixels = IntArray(width * height)
        scaled.getPixels(pixels, 0, width, 0, 0, width, height)
        val luma = IntArray(pixels.size) { i ->
            val color = pixels[i]
            (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114) / 1000
        }
        return PanelDetector.detect(luma, width, height, rightToLeft)
    }

    private fun bounds(index: Int): Pair<Int, Int>? = try {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        archive.openPage(index).use { BitmapFactory.decodeStream(it, null, options) }
        if (options.outWidth > 0 && options.outHeight > 0) options.outWidth to options.outHeight else null
    } catch (e: IOException) {
        Log.w(TAG, "Could not read page $index", e)
        null
    }

    private fun decode(index: Int, maxWidth: Int, maxHeight: Int): Bitmap? {
        val (width, height) = bounds(index) ?: return null
        aspects[index] = height.toFloat() / width
        // The largest power-of-two reduction that still leaves at least the size asked for.
        var sample = 1
        while (width / (sample * 2) >= maxWidth && height / (sample * 2) >= maxHeight) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = try {
            archive.openPage(index).use { BitmapFactory.decodeStream(it, null, options) }
        } catch (e: IOException) {
            Log.w(TAG, "Could not decode page $index", e)
            null
        } ?: return null
        // Fit within the box and within a memory budget; tall webtoon strips would otherwise run to hundreds of MB.
        val fit = minOf(1f, maxWidth.toFloat() / decoded.width, maxHeight.toFloat() / decoded.height)
        val budget = sqrt(MAX_PIXELS.toFloat() / (decoded.width.toLong() * decoded.height)).coerceAtMost(1f)
        val factor = minOf(fit, budget)
        if (factor >= 0.98f) return decoded
        val scaled = Bitmap.createScaledBitmap(
            decoded,
            max(1, (decoded.width * factor).roundToInt()),
            max(1, (decoded.height * factor).roundToInt()),
            true,
        )
        if (scaled != decoded) decoded.recycle()
        return scaled
    }

    override fun close() {
        closed = true
        bitmaps.evictAll()
        runCatching { archive.close() }
    }

    private companion object {
        const val TAG = "ComicPages"
        const val DEFAULT_ASPECT = 1.5f
        const val DETECTION_SIZE = 640
        const val MAX_PIXELS = 8_000_000L

        fun cacheBytes(): Int = (Runtime.getRuntime().maxMemory() / 5).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}
