package dk.azp.jellybook.ui.reader.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * A PDF opened with the platform renderer. The renderer allows one page open at a time, so every call runs on a single
 * thread of its own; rendered pages are cached by size, since turning back a page is common.
 */
class PdfDocument(file: File) : Closeable {

    private val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "pdf-renderer") }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = try {
        PdfRenderer(descriptor)
    } catch (e: Exception) {
        descriptor.close()
        executor.shutdown()
        throw e
    }

    @Volatile
    private var closed = false

    private val cache = object : LruCache<String, Bitmap>(cacheBytes()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    val pageCount: Int = renderer.pageCount

    /** Height over width of every page, so a scrolling list can reserve the right space before a page is drawn. */
    suspend fun aspectRatios(): FloatArray = withContext(dispatcher) {
        FloatArray(pageCount) { index ->
            if (closed) return@FloatArray DEFAULT_ASPECT
            val page = renderer.openPage(index)
            try {
                if (page.width > 0) page.height.toFloat() / page.width else DEFAULT_ASPECT
            } finally {
                page.close()
            }
        }
    }

    /** Renders a page [widthPx] wide on white paper, as PDFs expect; returns null once the document is closed. */
    suspend fun render(index: Int, widthPx: Int): Bitmap? {
        val width = widthPx.coerceIn(1, MAX_RENDER_WIDTH)
        val key = "$index:$width"
        cache.get(key)?.let { return it }
        if (closed) return null
        return withContext(dispatcher) {
            if (closed || index !in 0 until pageCount) return@withContext null
            cache.get(key)?.let { return@withContext it }
            val page = renderer.openPage(index)
            try {
                val height = (width.toLong() * page.height / page.width.coerceAtLeast(1)).toInt().coerceIn(1, MAX_RENDER_WIDTH * 4)
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                cache.put(key, bitmap)
                bitmap
            } finally {
                page.close()
            }
        }
    }

    override fun close() {
        closed = true
        cache.evictAll()
        // Queued behind any page still being drawn, so the renderer is never closed under it.
        executor.execute {
            runCatching { renderer.close() }
            runCatching { descriptor.close() }
        }
        executor.shutdown()
    }

    private companion object {
        const val DEFAULT_ASPECT = 1.414f
        const val MAX_RENDER_WIDTH = 4096

        fun cacheBytes(): Int = (Runtime.getRuntime().maxMemory() / 6).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}
