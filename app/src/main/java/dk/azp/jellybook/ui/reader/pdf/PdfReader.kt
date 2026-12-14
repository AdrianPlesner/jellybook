package dk.azp.jellybook.ui.reader.pdf

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import dk.azp.jellybook.data.reading.PageColors
import dk.azp.jellybook.data.reading.ReaderSettings
import dk.azp.jellybook.ui.reader.ReaderNavigator
import dk.azp.jellybook.ui.reader.TapZone
import dk.azp.jellybook.ui.reader.ZoomState
import dk.azp.jellybook.ui.reader.rememberZoomState
import dk.azp.jellybook.ui.reader.tapZoneOf
import dk.azp.jellybook.ui.reader.zoomable
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * A PDF as one continuous scroll of pages or as pages turned sideways. Pages are drawn in the reader's colours unless the
 * reader is told to keep the originals; pinch to zoom, and zoomed pages are drawn again at the higher resolution.
 */
@Composable
fun PdfReader(
    document: PdfDocument,
    settings: ReaderSettings,
    startPage: Int,
    navigator: ReaderNavigator,
    contentPadding: PaddingValues,
    onPage: (page: Int) -> Unit,
    onTap: (TapZone) -> Unit,
) {
    val aspects by produceState<FloatArray?>(null, document) { value = document.aspectRatios() }
    val background = Color(settings.backgroundColor)
    val colorFilter = remember(settings.pdfRecolor, settings.textColor, settings.backgroundColor) {
        if (settings.pdfRecolor) ColorFilter.colorMatrix(ColorMatrix(PageColors.recolor(settings.textColor, settings.backgroundColor))) else null
    }
    val currentOnTap by rememberUpdatedState(onTap)
    val zoom = rememberZoomState()
    var renderScale by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(zoom) {
        // Sharper pages once a zoom gesture has settled, not on every frame of it.
        snapshotFlow { zoom.scale }.collectLatest { scale ->
            delay(RERENDER_DELAY_MS)
            renderScale = ((scale.coerceIn(1f, MAX_RENDER_SCALE) * 2).roundToInt() / 2f)
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(background)
            .pointerInput(Unit) { detectTapGestures { offset -> currentOnTap(tapZoneOf(offset.x, size.width)) } },
    ) {
        val ratios = aspects ?: return@BoxWithConstraints
        val widthPx = constraints.maxWidth
        val heightPx = constraints.maxHeight
        if (settings.pdfScroll) {
            ScrollingPages(document, ratios, startPage, widthPx, heightPx, renderScale, colorFilter, zoom, navigator, contentPadding, onPage)
        } else {
            TurnedPages(document, ratios, startPage, widthPx, heightPx, renderScale, colorFilter, zoom, navigator, onPage)
        }
    }
}

@Composable
private fun ScrollingPages(
    document: PdfDocument,
    ratios: FloatArray,
    startPage: Int,
    widthPx: Int,
    heightPx: Int,
    renderScale: Float,
    colorFilter: ColorFilter?,
    zoom: ZoomState,
    navigator: ReaderNavigator,
    contentPadding: PaddingValues,
    onPage: (Int) -> Unit,
) {
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = startPage.coerceIn(0, (ratios.size - 1).coerceAtLeast(0)))
    val scope = rememberCoroutineScope()
    val currentOnPage by rememberUpdatedState(onPage)
    SideEffect {
        navigator.next = { scope.launch { listState.animateScrollBy(heightPx * PAGE_SCROLL_FRACTION) } }
        navigator.previous = { scope.launch { listState.animateScrollBy(-heightPx * PAGE_SCROLL_FRACTION) } }
        navigator.seek = { fraction -> scope.launch { listState.scrollToItem(pageFor(fraction, ratios.size)) } }
    }
    LaunchedEffect(listState) {
        snapshotFlow { visiblePage(listState, ratios.size) }.distinctUntilChanged().collect { currentOnPage(it) }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().zoomable(zoom) { overflow -> listState.dispatchRawDelta(-overflow) },
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(PAGE_GAP),
    ) {
        items(ratios.size) { index ->
            PdfPage(
                document = document,
                index = index,
                renderWidthPx = (widthPx * renderScale).toInt(),
                colorFilter = colorFilter,
                modifier = Modifier.fillMaxWidth().aspectRatio(1f / ratios[index]),
            )
        }
    }
}

@Composable
private fun TurnedPages(
    document: PdfDocument,
    ratios: FloatArray,
    startPage: Int,
    widthPx: Int,
    heightPx: Int,
    renderScale: Float,
    colorFilter: ColorFilter?,
    zoom: ZoomState,
    navigator: ReaderNavigator,
    onPage: (Int) -> Unit,
) {
    val pagerState = rememberPagerState(initialPage = startPage.coerceIn(0, (ratios.size - 1).coerceAtLeast(0))) { ratios.size }
    val scope = rememberCoroutineScope()
    val currentOnPage by rememberUpdatedState(onPage)
    val density = LocalDensity.current
    SideEffect {
        navigator.next = { scope.launch { pagerState.scrollToPage((pagerState.currentPage + 1).coerceAtMost(ratios.size - 1)) } }
        navigator.previous = { scope.launch { pagerState.scrollToPage((pagerState.currentPage - 1).coerceAtLeast(0)) } }
        navigator.seek = { fraction -> scope.launch { pagerState.scrollToPage(pageFor(fraction, ratios.size)) } }
    }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.collect { page ->
            zoom.reset()
            currentOnPage(page)
        }
    }
    HorizontalPager(
        state = pagerState,
        userScrollEnabled = !zoom.isZoomed,
        beyondViewportPageCount = 1,
        modifier = Modifier.fillMaxSize().zoomable(zoom),
    ) { index ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val ratio = ratios[index]
            // Fit the whole page on the screen.
            val fitWidth = minOf(widthPx.toFloat(), heightPx / ratio)
            PdfPage(
                document = document,
                index = index,
                renderWidthPx = (fitWidth * renderScale).toInt(),
                colorFilter = colorFilter,
                modifier = with(density) { Modifier.size(fitWidth.toDp(), (fitWidth * ratio).toDp()) },
            )
        }
    }
}

@Composable
private fun PdfPage(document: PdfDocument, index: Int, renderWidthPx: Int, colorFilter: ColorFilter?, modifier: Modifier) {
    // Keeps showing the previous rendering while a sharper one is drawn.
    var image by remember(document, index) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(document, index, renderWidthPx) {
        document.render(index, renderWidthPx)?.let { image = it.asImageBitmap() }
    }
    Box(modifier) {
        image?.let {
            Image(
                bitmap = it,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.FillBounds,
                colorFilter = colorFilter,
                filterQuality = FilterQuality.High,
            )
        }
    }
}

/** The page most of the screen shows; the last page once the list cannot scroll any further. */
private fun visiblePage(state: LazyListState, count: Int): Int {
    if (count == 0) return 0
    if (!state.canScrollForward && state.layoutInfo.totalItemsCount > 0) return count - 1
    val first = state.layoutInfo.visibleItemsInfo.firstOrNull() ?: return state.firstVisibleItemIndex
    val hiddenShare = state.firstVisibleItemScrollOffset.toFloat() / first.size.coerceAtLeast(1)
    return (if (hiddenShare > 0.6f) first.index + 1 else first.index).coerceIn(0, count - 1)
}

private fun pageFor(fraction: Float, count: Int): Int = (fraction.coerceIn(0f, 1f) * (count - 1)).roundToInt().coerceIn(0, (count - 1).coerceAtLeast(0))

private val PAGE_GAP = 8.dp
private const val PAGE_SCROLL_FRACTION = 0.85f
private const val RERENDER_DELAY_MS = 250L
private const val MAX_RENDER_SCALE = 3f
