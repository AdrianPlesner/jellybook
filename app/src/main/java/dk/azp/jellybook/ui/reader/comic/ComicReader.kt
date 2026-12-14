package dk.azp.jellybook.ui.reader.comic

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dk.azp.jellybook.data.reading.ComicMode
import dk.azp.jellybook.data.reading.PageColors
import dk.azp.jellybook.data.reading.ReaderSettings
import dk.azp.jellybook.data.reading.comic.PanelRect
import dk.azp.jellybook.ui.reader.ReaderNavigator
import dk.azp.jellybook.ui.reader.TapZone
import dk.azp.jellybook.ui.reader.rememberZoomState
import dk.azp.jellybook.ui.reader.tapZoneOf
import dk.azp.jellybook.ui.reader.zoomable
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** A spot in a comic: a page, and the panel on it for the panel-by-panel view. */
@Serializable
data class ComicLocator(val page: Int, val panel: Int = 0)

/**
 * Shows a comic as pages turned sideways, as one vertical strip, or one panel at a time. Right-to-left comics (manga)
 * reverse the page order and the panel order within a row. [onTap] gets taps already mirrored for right-to-left
 * comics, so [TapZone.RIGHT] always means forward; moving is left to [navigator].
 */
@Composable
fun ComicReader(
    pages: ComicPages,
    settings: ReaderSettings,
    start: ComicLocator,
    navigator: ReaderNavigator,
    contentPadding: PaddingValues,
    onPosition: (ComicLocator) -> Unit,
    onTap: (TapZone) -> Unit,
) {
    val rightToLeft = settings.comicRightToLeft
    val colorFilter = remember(settings.comicDim) {
        if (settings.comicDim > 0.01f) ColorFilter.colorMatrix(ColorMatrix(PageColors.dim(settings.comicDim))) else null
    }
    // Taps keep their meaning on screen: in a right-to-left comic, the left edge goes forward.
    val currentOnTap by rememberUpdatedState(onTap)
    val mappedTap: (TapZone) -> Unit = { zone ->
        val mapped = if (!rightToLeft) {
            zone
        } else {
            when (zone) {
                TapZone.LEFT -> TapZone.RIGHT
                TapZone.RIGHT -> TapZone.LEFT
                TapZone.CENTER -> TapZone.CENTER
            }
        }
        currentOnTap(mapped)
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val size = IntSize(constraints.maxWidth, constraints.maxHeight)
        when (settings.comicMode) {
            ComicMode.PAGE -> TurnedPages(pages, size, start, rightToLeft, colorFilter, navigator, onPosition, mappedTap)
            ComicMode.SCROLL -> ScrollingPages(pages, size, start, colorFilter, navigator, contentPadding, onPosition, mappedTap)
            ComicMode.PANEL -> PanelByPanel(pages, size, start, rightToLeft, colorFilter, navigator, onPosition, mappedTap)
        }
    }
}

@Composable
private fun TurnedPages(
    pages: ComicPages,
    size: IntSize,
    start: ComicLocator,
    rightToLeft: Boolean,
    colorFilter: ColorFilter?,
    navigator: ReaderNavigator,
    onPosition: (ComicLocator) -> Unit,
    onTap: (TapZone) -> Unit,
) {
    val count = pages.pageCount
    val pagerState = rememberPagerState(initialPage = start.page.coerceIn(0, count - 1)) { count }
    val scope = rememberCoroutineScope()
    val zoom = rememberZoomState()
    val currentOnPosition by rememberUpdatedState(onPosition)
    SideEffect {
        navigator.next = { scope.launch { pagerState.scrollToPage((pagerState.currentPage + 1).coerceAtMost(count - 1)) } }
        navigator.previous = { scope.launch { pagerState.scrollToPage((pagerState.currentPage - 1).coerceAtLeast(0)) } }
        navigator.seek = { fraction -> scope.launch { pagerState.scrollToPage(pageFor(fraction, count)) } }
    }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.collect { page ->
            zoom.reset()
            currentOnPosition(ComicLocator(page))
        }
    }
    HorizontalPager(
        state = pagerState,
        reverseLayout = rightToLeft,
        userScrollEnabled = !zoom.isZoomed,
        beyondViewportPageCount = 1,
        modifier = Modifier
            .fillMaxSize()
            .tapZones(onTap)
            .zoomable(zoom),
    ) { index ->
        PageImage(pages, index, size, colorFilter, ContentScale.Fit, Modifier.fillMaxSize())
    }
}

@Composable
private fun ScrollingPages(
    pages: ComicPages,
    size: IntSize,
    start: ComicLocator,
    colorFilter: ColorFilter?,
    navigator: ReaderNavigator,
    contentPadding: PaddingValues,
    onPosition: (ComicLocator) -> Unit,
    onTap: (TapZone) -> Unit,
) {
    val count = pages.pageCount
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = start.page.coerceIn(0, count - 1))
    val scope = rememberCoroutineScope()
    val zoom = rememberZoomState()
    val currentOnPosition by rememberUpdatedState(onPosition)
    SideEffect {
        navigator.next = { scope.launch { listState.animateScrollBy(size.height * SCROLL_FRACTION) } }
        navigator.previous = { scope.launch { listState.animateScrollBy(-size.height * SCROLL_FRACTION) } }
        navigator.seek = { fraction -> scope.launch { listState.scrollToItem(pageFor(fraction, count)) } }
    }
    LaunchedEffect(listState) {
        snapshotFlow { if (!listState.canScrollForward) count - 1 else listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { currentOnPosition(ComicLocator(it)) }
    }
    LazyColumn(
        state = listState,
        contentPadding = contentPadding,
        modifier = Modifier
            .fillMaxSize()
            .tapZones(onTap)
            .zoomable(zoom) { overflow -> listState.dispatchRawDelta(-overflow) },
    ) {
        items(count) { index ->
            var aspect by remember(index) { mutableFloatStateOf(DEFAULT_ASPECT) }
            LaunchedEffect(index) { aspect = pages.aspect(index) }
            PageImage(
                pages = pages,
                index = index,
                size = IntSize(size.width, (size.width * aspect).roundToInt().coerceAtLeast(1)),
                colorFilter = colorFilter,
                contentScale = ContentScale.FillWidth,
                modifier = Modifier.fillMaxWidth().aspectRatio(1f / aspect),
            )
        }
    }
}

/**
 * One panel at a time. The page is scaled so the panel fills the screen and slides to the next panel; everything around
 * the panel is blacked out, which keeps the eye on the panel and the screen dark. Pages that cannot be divided into
 * panels are shown whole.
 */
@Composable
private fun PanelByPanel(
    pages: ComicPages,
    size: IntSize,
    start: ComicLocator,
    rightToLeft: Boolean,
    colorFilter: ColorFilter?,
    navigator: ReaderNavigator,
    onPosition: (ComicLocator) -> Unit,
    onTap: (TapZone) -> Unit,
) {
    val count = pages.pageCount
    var page by remember { mutableIntStateOf(start.page.coerceIn(0, count - 1)) }
    var panel by remember { mutableIntStateOf(start.panel) }
    var image by remember { mutableStateOf<ImageBitmap?>(null) }
    var imagePage by remember { mutableIntStateOf(-1) }
    var panels by remember { mutableStateOf<List<PanelRect>?>(null) }
    val currentOnPosition by rememberUpdatedState(onPosition)
    val decodeWidth = (size.width * PANEL_DECODE_SCALE).roundToInt()
    val decodeHeight = (size.height * PANEL_DECODE_SCALE).roundToInt()

    LaunchedEffect(page, rightToLeft, size) {
        panels = null
        val bitmap = pages.page(page, decodeWidth, decodeHeight)
        val found = pages.panels(page, rightToLeft)
        image = bitmap?.asImageBitmap()
        imagePage = page
        panels = found
        panel = if (panel == LAST_PANEL) found.lastIndex else panel.coerceIn(0, found.lastIndex)
        // Ready the next page while this one is read.
        if (page + 1 < count) {
            pages.page(page + 1, decodeWidth, decodeHeight)
            pages.panels(page + 1, rightToLeft)
        }
    }
    LaunchedEffect(page, panel, panels) {
        if (panels != null && panel >= 0) currentOnPosition(ComicLocator(page, panel))
    }

    fun forward() {
        val list = panels ?: return
        when {
            panel < list.lastIndex -> panel++
            page < count - 1 -> {
                page++
                panel = 0
            }
        }
    }

    fun backward() {
        if (panels == null) return
        when {
            panel > 0 -> panel--
            page > 0 -> {
                page--
                panel = LAST_PANEL
            }
        }
    }

    SideEffect {
        navigator.next = ::forward
        navigator.previous = ::backward
        navigator.seek = { fraction ->
            page = pageFor(fraction, count)
            panel = 0
        }
    }

    val padding = with(LocalDensity.current) { PANEL_MARGIN.toPx() }
    val scale = remember { Animatable(1f) }
    val offsetX = remember { Animatable(0f) }
    val offsetY = remember { Animatable(0f) }
    var shownPage by remember { mutableIntStateOf(-1) }
    val bitmap = image
    val panelList = panels
    val target = if (bitmap != null && panelList != null && imagePage == page && panel in panelList.indices) {
        panelView(panelList[panel], bitmap.width, bitmap.height, size, padding)
    } else {
        null
    }
    LaunchedEffect(target) {
        val goal = target ?: return@LaunchedEffect
        if (shownPage != imagePage) {
            // A new page starts at its first (or last) panel; sliding in from the old page's panel would be confusing.
            scale.snapTo(goal.scale)
            offsetX.snapTo(goal.offset.x)
            offsetY.snapTo(goal.offset.y)
            shownPage = imagePage
        } else {
            val spec = tween<Float>(PANEL_ANIMATION_MS, easing = FastOutSlowInEasing)
            coroutineScope {
                launch { scale.animateTo(goal.scale, spec) }
                launch { offsetX.animateTo(goal.offset.x, spec) }
                launch { offsetY.animateTo(goal.offset.y, spec) }
            }
        }
    }

    val swipeThreshold = with(LocalDensity.current) { SWIPE_THRESHOLD.toPx() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .tapZones(onTap)
            .pointerInput(rightToLeft) {
                var travelled = 0f
                detectHorizontalDragGestures(
                    onDragStart = { travelled = 0f },
                    onDragEnd = {
                        if (abs(travelled) > swipeThreshold) {
                            val towardsStart = travelled > 0
                            if (towardsStart != rightToLeft) backward() else forward()
                        }
                    },
                ) { change, amount ->
                    change.consume()
                    travelled += amount
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null && panelList != null && shownPage == imagePage && imagePage == page) {
            Canvas(Modifier.fillMaxSize()) {
                val s = scale.value
                val origin = Offset(offsetX.value, offsetY.value)
                withTransform({
                    translate(origin.x, origin.y)
                    scale(s, s, pivot = Offset.Zero)
                }) {
                    drawImage(bitmap, filterQuality = FilterQuality.High, colorFilter = colorFilter)
                }
                // Black out everything but the current panel.
                val shown = panelList.getOrNull(panel)
                if (shown != null && shown != PanelRect.WHOLE_PAGE) {
                    val rect = Rect(
                        left = origin.x + shown.left * bitmap.width * s,
                        top = origin.y + shown.top * bitmap.height * s,
                        right = origin.x + shown.right * bitmap.width * s,
                        bottom = origin.y + shown.bottom * bitmap.height * s,
                    )
                    val veil = Color.Black.copy(alpha = OUTSIDE_PANEL_ALPHA)
                    drawRect(veil, Offset.Zero, Size(this.size.width, rect.top.coerceAtLeast(0f)))
                    drawRect(veil, Offset(0f, rect.bottom), Size(this.size.width, (this.size.height - rect.bottom).coerceAtLeast(0f)))
                    drawRect(veil, Offset(0f, rect.top), Size(rect.left.coerceAtLeast(0f), rect.height))
                    drawRect(veil, Offset(rect.right, rect.top), Size((this.size.width - rect.right).coerceAtLeast(0f), rect.height))
                }
            }
        }
    }
}

/** Scale and position that centre [panel] on a screen of [screen] size, leaving [padding] around it. */
internal data class PanelView(val scale: Float, val offset: Offset)

internal fun panelView(panel: PanelRect, imageWidth: Int, imageHeight: Int, screen: IntSize, padding: Float): PanelView {
    val panelWidth = (panel.width * imageWidth).coerceAtLeast(1f)
    val panelHeight = (panel.height * imageHeight).coerceAtLeast(1f)
    val fitPage = minOf(screen.width.toFloat() / imageWidth, screen.height.toFloat() / imageHeight)
    val usableWidth = (screen.width - 2 * padding).coerceAtLeast(1f)
    val usableHeight = (screen.height - 2 * padding).coerceAtLeast(1f)
    val scale = minOf(usableWidth / panelWidth, usableHeight / panelHeight).coerceAtMost(fitPage * MAX_PANEL_ZOOM)
    val centerX = (panel.left * imageWidth + panelWidth / 2f) * scale
    val centerY = (panel.top * imageHeight + panelHeight / 2f) * scale
    return PanelView(scale, Offset(screen.width / 2f - centerX, screen.height / 2f - centerY))
}

@Composable
private fun PageImage(
    pages: ComicPages,
    index: Int,
    size: IntSize,
    colorFilter: ColorFilter?,
    contentScale: ContentScale,
    modifier: Modifier,
) {
    var image by remember(index) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(index, size) {
        val width = (size.width * PAGE_DECODE_SCALE).roundToInt()
        val height = (size.height * PAGE_DECODE_SCALE).roundToInt()
        pages.page(index, width, height)?.let { image = it.asImageBitmap() }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        image?.let {
            Image(
                bitmap = it,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
                colorFilter = colorFilter,
                filterQuality = FilterQuality.High,
            )
        }
    }
}

@Composable
private fun Modifier.tapZones(onTap: (TapZone) -> Unit): Modifier {
    val currentOnTap by rememberUpdatedState(onTap)
    return pointerInput(Unit) { detectTapGestures { offset -> currentOnTap(tapZoneOf(offset.x, size.width)) } }
}

private fun pageFor(fraction: Float, count: Int): Int = (fraction.coerceIn(0f, 1f) * (count - 1)).roundToInt().coerceIn(0, (count - 1).coerceAtLeast(0))

private const val LAST_PANEL = -1
private const val DEFAULT_ASPECT = 1.5f
private const val SCROLL_FRACTION = 0.85f
private const val PAGE_DECODE_SCALE = 1.5f
private const val PANEL_DECODE_SCALE = 2f
private const val MAX_PANEL_ZOOM = 4f
private const val PANEL_ANIMATION_MS = 350
private const val OUTSIDE_PANEL_ALPHA = 0.92f
private val PANEL_MARGIN = 8.dp
private val SWIPE_THRESHOLD = 56.dp
