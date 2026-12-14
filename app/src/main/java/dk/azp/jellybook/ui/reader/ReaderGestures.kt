package dk.azp.jellybook.ui.reader

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize

/** Where on the screen a tap landed: the outer thirds turn pages, the middle shows the controls. */
enum class TapZone { LEFT, CENTER, RIGHT }

fun tapZoneOf(x: Float, width: Int): TapZone {
    if (width <= 0) return TapZone.CENTER
    val fraction = x / width
    return when {
        fraction < EDGE_FRACTION -> TapZone.LEFT
        fraction > 1f - EDGE_FRACTION -> TapZone.RIGHT
        else -> TapZone.CENTER
    }
}

private const val EDGE_FRACTION = 0.3f

/** Pinch zoom for pages and pictures. Scale 1 is the page fitted to the screen. */
@Stable
class ZoomState {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set

    val isZoomed: Boolean get() = scale > 1.01f

    internal var size: IntSize = IntSize.Zero

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    /**
     * Scales by [zoom] around [centroid] and moves by [pan], keeping the content covering the screen. Returns the part
     * of the vertical pan that could not be applied because the content's edge was reached.
     */
    internal fun transform(zoom: Float, pan: Offset, centroid: Offset): Float {
        val newScale = (scale * zoom).coerceIn(1f, MAX_SCALE)
        val applied = newScale / scale
        val center = Offset(size.width / 2f, size.height / 2f)
        val fromCenter = centroid - center
        val scaled = offset * applied + fromCenter * (1f - applied) + pan
        scale = newScale
        val maxX = (scale - 1f) * size.width / 2f
        val maxY = (scale - 1f) * size.height / 2f
        val clamped = Offset(scaled.x.coerceIn(-maxX, maxX), scaled.y.coerceIn(-maxY, maxY))
        offset = if (scale <= 1.01f) Offset.Zero else clamped
        return scaled.y - clamped.y
    }

    companion object {
        const val MAX_SCALE = 5f
    }
}

@Composable
fun rememberZoomState(): ZoomState = remember { ZoomState() }

/**
 * Two fingers zoom; once zoomed in, one finger pans. Events are taken before the content sees them, so a zoomed page does
 * not also scroll or swipe. [onVerticalOverflow] receives the part of a pan that runs past the top or bottom edge, in
 * content pixels and positive when the finger moves down, which a scrolling list uses to keep scrolling while zoomed.
 */
fun Modifier.zoomable(state: ZoomState, onVerticalOverflow: ((Float) -> Unit)? = null): Modifier = this
    .onSizeChanged { state.size = it }
    .pointerInput(state) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val fingers = event.changes.count { it.pressed }
                if (fingers >= 2 || state.isZoomed) {
                    val zoom = if (fingers >= 2) event.calculateZoom() else 1f
                    val pan = event.calculatePan()
                    val overflow = state.transform(zoom, pan, event.calculateCentroid(useCurrent = true))
                    if (overflow != 0f) onVerticalOverflow?.invoke(overflow / state.scale)
                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                }
            } while (event.changes.any { it.pressed })
        }
    }
    .graphicsLayer {
        scaleX = state.scale
        scaleY = state.scale
        translationX = state.offset.x
        translationY = state.offset.y
    }
