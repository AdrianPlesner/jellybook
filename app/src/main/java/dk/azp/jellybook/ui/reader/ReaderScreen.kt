package dk.azp.jellybook.ui.reader

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dk.azp.jellybook.AppContainer
import dk.azp.jellybook.data.model.ReadingFormat
import dk.azp.jellybook.data.reading.ComicMode
import dk.azp.jellybook.data.reading.ReaderBrightness
import dk.azp.jellybook.data.reading.ReaderSettings
import dk.azp.jellybook.data.reading.epub.EpubPublication
import dk.azp.jellybook.ui.formatBytes
import dk.azp.jellybook.ui.reader.comic.ComicReader
import dk.azp.jellybook.ui.reader.epub.EpubController
import dk.azp.jellybook.ui.reader.epub.EpubInsets
import dk.azp.jellybook.ui.reader.epub.EpubReader
import dk.azp.jellybook.ui.reader.pdf.PdfReader

/**
 * Reads an ebook or a comic. The book fills the screen; a tap in the middle brings up the controls, taps at the edges and
 * the volume keys turn pages. Built for reading in the dark: the controls are always dark, the page defaults to dim text
 * on black, and the brightness can go below what the screen itself allows.
 */
@Composable
fun ReaderScreen(container: AppContainer, bookId: String, onBack: () -> Unit) {
    val viewModel: ReaderViewModel = viewModel(key = "reader-$bookId") { ReaderViewModel(container, bookId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    var chromeVisible by rememberSaveable { mutableStateOf(false) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var contentsOpen by rememberSaveable { mutableStateOf(false) }
    var lastActivity by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val navigator = viewModel.navigator
    val epubController = remember { EpubController() }

    val close = {
        viewModel.flush()
        onBack()
    }
    BackHandler {
        when {
            chromeVisible -> chromeVisible = false
            else -> close()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.flush() }
    ReaderWindowEffects(settings.brightness, settings.keepScreenOn, lastActivity)

    DisposableEffect(settings.volumeKeysTurnPages) {
        container.readerKeys.handler = if (settings.volumeKeysTurnPages) {
            { forward ->
                lastActivity = System.currentTimeMillis()
                if (forward) navigator.next() else navigator.previous()
            }
        } else {
            null
        }
        onDispose { container.readerKeys.handler = null }
    }

    val onTap: (TapZone) -> Unit = { zone ->
        lastActivity = System.currentTimeMillis()
        when {
            chromeVisible -> chromeVisible = false
            zone == TapZone.LEFT -> navigator.previous()
            zone == TapZone.RIGHT -> navigator.next()
            else -> chromeVisible = true
        }
    }

    ReaderTheme {
        Box(Modifier.fillMaxSize().background(Color(settings.backgroundColor))) {
            val content = state.content
            if (content != null) {
                BookContent(content, state, settings, viewModel, navigator, epubController, onTap) {
                    lastActivity = System.currentTimeMillis()
                }
                Footer(state.positionLabel, settings, content)
            } else {
                PhaseScreen(state.phase, state.book?.format, onRetry = viewModel::retry, onBack = close, onDownload = viewModel::downloadOverMeteredNetwork)
            }

            ReaderBrightnessVeil(settings.brightness)

            ReaderChrome(
                visible = chromeVisible && content != null,
                title = state.book?.title.orEmpty(),
                progression = state.progression,
                positionLabel = state.positionLabel,
                showContents = content is ReaderContent.Epub,
                onBack = close,
                onContents = {
                    chromeVisible = false
                    contentsOpen = true
                },
                onSettings = {
                    chromeVisible = false
                    settingsOpen = true
                },
                onSeek = { fraction ->
                    lastActivity = System.currentTimeMillis()
                    navigator.seek(fraction)
                },
            )

            val format = state.book?.format
            if (settingsOpen && format != null) {
                ReaderSettingsSheet(
                    format = format,
                    settings = settings,
                    onChange = viewModel::updateSettings,
                    onRemoveDownload = {
                        settingsOpen = false
                        viewModel.removeDownload()
                        onBack()
                    },
                    onDismiss = { settingsOpen = false },
                )
            }
            val epub = content as? ReaderContent.Epub
            if (contentsOpen && epub != null) {
                ContentsSheet(
                    publication = epub.publication,
                    currentIndex = viewModel.epubStart()?.index ?: 0,
                    onSelect = { index, fragment ->
                        contentsOpen = false
                        epubController.goTo(index, 0f, fragment)
                    },
                    onDismiss = { contentsOpen = false },
                )
            }
        }
    }
}

@Composable
private fun BookContent(
    content: ReaderContent,
    state: ReaderViewModel.State,
    settings: ReaderSettings,
    viewModel: ReaderViewModel,
    navigator: ReaderNavigator,
    epubController: EpubController,
    onTap: (TapZone) -> Unit,
    onActivity: () -> Unit,
) {
    val cutout = WindowInsets.displayCutout.asPaddingValues()
    val layoutDirection = LocalLayoutDirection.current
    val density = LocalDensity.current
    val topPx = with(density) { (cutout.calculateTopPadding() + 12.dp).roundToPx() }
    val bottomPx = with(density) { (cutout.calculateBottomPadding() + FOOTER_HEIGHT).roundToPx() }
    val listPadding = PaddingValues(top = cutout.calculateTopPadding(), bottom = cutout.calculateBottomPadding() + FOOTER_HEIGHT)
    Box(
        Modifier
            .fillMaxSize()
            .padding(start = cutout.calculateStartPadding(layoutDirection), end = cutout.calculateEndPadding(layoutDirection)),
    ) {
        when (content) {
            is ReaderContent.Epub -> {
                val publication = content.publication
                // Only read when the web view is created; later position changes must not reload the book.
                val start = remember(publication) { viewModel.epubStart() }
                navigator.next = epubController::next
                navigator.previous = epubController::previous
                navigator.seek = { fraction ->
                    val (index, progression) = publication.weights.locate(fraction)
                    epubController.goTo(index, progression)
                }
                EpubReader(
                    publication = publication,
                    settings = settings,
                    start = start,
                    insets = EpubInsets(topPx, bottomPx),
                    controller = epubController,
                    onLocation = { location ->
                        onActivity()
                        viewModel.onEpubLocation(location)
                    },
                    onTap = onTap,
                    onSwipe = { forward -> if (forward) navigator.next() else navigator.previous() },
                    onError = { message -> android.util.Log.w("ReaderScreen", message) },
                )
            }

            is ReaderContent.Pdf -> {
                val start = remember(content) { viewModel.comicStart().page }
                PdfReader(
                    document = content.document,
                    settings = settings,
                    startPage = start,
                    navigator = navigator,
                    contentPadding = listPadding,
                    onPage = { page ->
                        onActivity()
                        viewModel.onPage(page, content.document.pageCount)
                    },
                    onTap = onTap,
                )
            }

            is ReaderContent.Comic -> {
                // Switching between page, strip and panel views continues from the current page.
                val start = remember(content, settings.comicMode) { viewModel.comicStart() }
                ComicReader(
                    pages = content.pages,
                    settings = settings,
                    start = start,
                    navigator = navigator,
                    contentPadding = listPadding,
                    onPosition = { locator ->
                        onActivity()
                        viewModel.onComicPosition(locator, content.pages.pageCount)
                    },
                    onTap = onTap,
                )
            }
        }
    }
}

/** A small, dim line at the bottom of the page: chapter and percentage, or page number. */
@Composable
private fun Footer(label: String, settings: ReaderSettings, content: ReaderContent) {
    if (label.isBlank()) return
    val panelView = content is ReaderContent.Comic && settings.comicMode == ComicMode.PANEL
    val color = if (content is ReaderContent.Epub || (content is ReaderContent.Pdf && settings.pdfRecolor)) {
        Color(settings.textColor).copy(alpha = 0.5f)
    } else {
        Color(0xFF6E6E6E)
    }
    Box(Modifier.fillMaxSize().navigationBarsPadding(), contentAlignment = if (panelView) Alignment.BottomEnd else Alignment.BottomCenter) {
        // An ebook in scroll mode runs under the footer, so the label sits on a band of the page colour. The band covers
        // only the margin the paged layout leaves empty anyway.
        val band = if (content is ReaderContent.Epub) {
            Modifier.fillMaxWidth().height(FOOTER_HEIGHT).background(Color(settings.backgroundColor))
        } else {
            Modifier
        }
        Box(band, contentAlignment = if (panelView) Alignment.CenterEnd else Alignment.Center) {
            Text(
                label,
                color = color,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
            )
        }
    }
}

/** Darkens the whole screen below the backlight's minimum; it does not take touches. */
@Composable
private fun ReaderBrightnessVeil(level: Float?) {
    val alpha = level?.let(ReaderBrightness::veilAlpha) ?: 0f
    if (alpha <= 0f) return
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = alpha)))
}

@Composable
private fun ReaderChrome(
    visible: Boolean,
    title: String,
    progression: Float,
    positionLabel: String,
    showContents: Boolean,
    onBack: () -> Unit,
    onContents: () -> Unit,
    onSettings: () -> Unit,
    onSeek: (Float) -> Unit,
) {
    AnimatedVisibility(visible = visible, enter = fadeIn(), exit = fadeOut()) {
        Box(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CHROME_BACKGROUND)
                    .statusBarsPadding()
                    .padding(horizontal = 4.dp, vertical = 4.dp)
                    .align(Alignment.TopCenter),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close book") }
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (showContents) {
                    IconButton(onClick = onContents) { Icon(Icons.AutoMirrored.Filled.List, contentDescription = "Contents") }
                }
                IconButton(onClick = onSettings) { Icon(Icons.Filled.Tune, contentDescription = "Reading settings") }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CHROME_BACKGROUND)
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .align(Alignment.BottomCenter),
            ) {
                // Follows the finger while dragging and only jumps when let go, so the book is not re-laid out per pixel.
                var dragging by remember { mutableStateOf(false) }
                var dragValue by remember { mutableFloatStateOf(progression) }
                Slider(
                    value = if (dragging) dragValue else progression,
                    onValueChange = {
                        dragging = true
                        dragValue = it
                    },
                    onValueChangeFinished = {
                        dragging = false
                        onSeek(dragValue)
                    },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        positionLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${((if (dragging) dragValue else progression) * 100).toInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ContentsSheet(publication: EpubPublication, currentIndex: Int, onSelect: (Int, String?) -> Unit, onDismiss: () -> Unit) {
    data class Line(val title: String, val depth: Int, val index: Int, val fragment: String?)

    val lines = remember(publication) {
        publication.toc.mapNotNull { entry -> entry.spineIndex?.let { Line(entry.title, entry.depth, it, entry.fragment) } }
            .ifEmpty { publication.spine.map { Line("Section ${it.index + 1}", 0, it.index, null) } }
    }
    val current = lines.indexOfLast { it.index <= currentIndex }.coerceAtLeast(0)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (current - 3).coerceAtLeast(0))
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text("Contents", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        LazyColumn(state = listState, modifier = Modifier.fillMaxWidth()) {
            itemsIndexed(lines) { position, line ->
                val isCurrent = position == current
                Text(
                    line.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(line.index, line.fragment) }
                        .padding(start = (24 + 16 * line.depth.coerceAtMost(4)).dp, end = 24.dp, top = 12.dp, bottom = 12.dp),
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** Everything before the book is on screen: fetching it, asking about mobile data, or saying why it cannot open. */
@Composable
private fun PhaseScreen(
    phase: ReaderViewModel.Phase,
    format: ReadingFormat?,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onDownload: () -> Unit,
) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        when (phase) {
            ReaderViewModel.Phase.Loading, ReaderViewModel.Phase.Ready ->
                CircularProgressIndicator(color = DIM_INDICATOR, strokeWidth = 2.dp)

            is ReaderViewModel.Phase.Preparing -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(phase.label, color = DIM_TEXT)
                Spacer(Modifier.height(12.dp))
                val fraction = phase.fraction
                if (fraction != null) {
                    LinearProgressIndicator(progress = { fraction }, color = DIM_INDICATOR, trackColor = Color(0xFF1A1A1A), modifier = Modifier.width(200.dp))
                } else {
                    LinearProgressIndicator(color = DIM_INDICATOR, trackColor = Color(0xFF1A1A1A), modifier = Modifier.width(200.dp))
                }
            }

            is ReaderViewModel.Phase.ConfirmMeteredDownload -> AlertDialog(
                onDismissRequest = onBack,
                title = { Text("Download over mobile data?") },
                text = {
                    val what = if (format?.isComic == true) "This comic" else "This book"
                    val size = phase.sizeBytes?.let { " is ${formatBytes(it)} and" } ?: ""
                    Text("$what$size has to be downloaded before it can be read. It stays on the device afterwards.")
                },
                confirmButton = { TextButton(onClick = onDownload) { Text("Download") } },
                dismissButton = { TextButton(onClick = onBack) { Text("Not now") } },
            )

            is ReaderViewModel.Phase.Failed -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text(phase.message, color = DIM_TEXT, textAlign = TextAlign.Center)
                Spacer(Modifier.height(16.dp))
                Row {
                    TextButton(onClick = onBack) { Text("Back") }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = onRetry) { Text("Try again") }
                }
            }
        }
    }
}

private val FOOTER_HEIGHT = 28.dp
private val CHROME_BACKGROUND = Color(0xF20C0C0C)
private val DIM_TEXT = Color(0xFF8A8A8A)
private val DIM_INDICATOR = Color(0xFF5A5A5A)
