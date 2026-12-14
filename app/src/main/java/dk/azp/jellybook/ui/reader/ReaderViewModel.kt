package dk.azp.jellybook.ui.reader

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dk.azp.jellybook.AppContainer
import dk.azp.jellybook.data.model.Book
import dk.azp.jellybook.data.model.ReadingFormat
import dk.azp.jellybook.data.reading.ReaderSettings
import dk.azp.jellybook.data.reading.comic.ComicArchives
import dk.azp.jellybook.data.reading.epub.EpubPublication
import dk.azp.jellybook.ui.reader.comic.ComicLocator
import dk.azp.jellybook.ui.reader.comic.ComicPages
import dk.azp.jellybook.ui.reader.epub.EpubLocation
import dk.azp.jellybook.ui.reader.epub.EpubLocator
import dk.azp.jellybook.ui.reader.pdf.PdfDocument
import java.io.Closeable
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/** An open book, ready for its reader. */
sealed interface ReaderContent {
    data class Epub(val publication: EpubPublication) : ReaderContent

    data class Pdf(val document: PdfDocument) : ReaderContent

    data class Comic(val pages: ComicPages) : ReaderContent
}

class ReaderViewModel(private val container: AppContainer, private val bookId: String) : ViewModel() {

    sealed interface Phase {
        data object Loading : Phase

        /** Fetching the file, or unpacking a comic; [fraction] is null while the size is unknown. */
        data class Preparing(val label: String, val fraction: Float?) : Phase

        /** The file would come over mobile data, so the user is asked first. */
        data class ConfirmMeteredDownload(val sizeBytes: Long?) : Phase

        data class Failed(val message: String) : Phase

        data object Ready : Phase
    }

    data class State(
        val book: Book? = null,
        val phase: Phase = Phase.Loading,
        val content: ReaderContent? = null,
        /** Where the reader should open: the saved position, or where the user was before a layout change. */
        val startLocator: String? = null,
        /** How far through the whole book the screen is, from 0 to 1. */
        val progression: Float = 0f,
        /** "Chapter 3", "Page 12 of 140": what the footer says. */
        val positionLabel: String = "",
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val stateFlow = MutableStateFlow(State())
    val state: StateFlow<State> = stateFlow

    val settings: StateFlow<ReaderSettings> =
        container.readerSettingsStore.settings.stateIn(viewModelScope, SharingStarted.Eagerly, ReaderSettings())

    val navigator = ReaderNavigator()

    private var saveJob: Job? = null
    private var pendingSave: Pair<String, Float>? = null
    private var opened: Closeable? = null

    init {
        load()
    }

    fun updateSettings(transform: (ReaderSettings) -> ReaderSettings) {
        viewModelScope.launch { container.readerSettingsStore.update(transform) }
    }

    fun downloadOverMeteredNetwork() {
        val book = stateFlow.value.book ?: return
        viewModelScope.launch { fetchAndOpen(book) }
    }

    fun retry() = load()

    fun onEpubLocation(location: EpubLocation) {
        val content = stateFlow.value.content as? ReaderContent.Epub ?: return
        val publication = content.publication
        val locator = EpubLocator(location.index, location.progression)
        // The end of what is on screen, so the last page reads as finished.
        val progression = publication.weights.totalProgression(location.endIndex, location.endProgression)
        val chapter = publication.toc.lastOrNull { (it.spineIndex ?: Int.MAX_VALUE) <= location.index }?.title
        val label = listOfNotNull(chapter, percent(progression)).joinToString(" · ")
        record(json.encodeToString(EpubLocator.serializer(), locator), progression, label)
    }

    /** A PDF page; stored in the same shape as a comic page. */
    fun onPage(page: Int, pageCount: Int) {
        val progression = if (pageCount <= 1) 1f else page.toFloat() / (pageCount - 1)
        record(json.encodeToString(ComicLocator.serializer(), ComicLocator(page)), progression, "Page ${page + 1} of $pageCount")
    }

    fun onComicPosition(locator: ComicLocator, pageCount: Int) {
        val progression = if (pageCount <= 1) 1f else locator.page.toFloat() / (pageCount - 1)
        record(json.encodeToString(ComicLocator.serializer(), locator), progression, "Page ${locator.page + 1} of $pageCount")
    }

    fun epubStart(): EpubLocator? = stateFlow.value.startLocator?.let { raw ->
        runCatching { json.decodeFromString(EpubLocator.serializer(), raw) }.getOrNull()
    }

    fun comicStart(): ComicLocator = stateFlow.value.startLocator
        ?.let { raw -> runCatching { json.decodeFromString(ComicLocator.serializer(), raw) }.getOrNull() }
        ?: ComicLocator(0)

    /** Saves the position now and publishes it to the server; called when the reader leaves the screen. */
    fun flush() {
        saveJob?.cancel()
        val pending = pendingSave
        pendingSave = null
        container.appScope.launch {
            if (pending != null) container.readingProgressRepository.save(bookId, pending.first, pending.second)
            container.readingProgressRepository.sync(bookId)
        }
    }

    fun removeDownload() {
        flush()
        container.appScope.launch { container.downloadRepository.removeDownload(bookId) }
    }

    override fun onCleared() {
        flush()
        opened?.let { resource -> container.appScope.launch(Dispatchers.IO) { runCatching { resource.close() } } }
        opened = null
    }

    private fun record(locator: String, progression: Float, label: String) {
        stateFlow.update { it.copy(startLocator = locator, progression = progression, positionLabel = label) }
        pendingSave = locator to progression
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(SAVE_DELAY_MS)
            pendingSave?.let { (savedLocator, savedProgression) ->
                container.readingProgressRepository.save(bookId, savedLocator, savedProgression)
            }
            pendingSave = null
        }
    }

    private fun load() {
        viewModelScope.launch {
            stateFlow.update { it.copy(phase = Phase.Loading) }
            val book = try {
                container.bookRepository.book(bookId)
            } catch (e: IOException) {
                container.downloadRepository.downloadedBook(bookId)
            }
            if (book == null || book.format == null) {
                stateFlow.update { it.copy(phase = Phase.Failed("This book is not downloaded and the server is unreachable.")) }
                return@launch
            }
            stateFlow.update { it.copy(book = book) }
            // A position saved on another device wins if it is newer; a slow server must not hold the book up.
            withTimeoutOrNull(SYNC_TIMEOUT_MS) { container.readingProgressRepository.sync(bookId) }
            val saved = container.readingProgressRepository.position(bookId)
            stateFlow.update { it.copy(startLocator = saved?.locator, progression = saved?.progression ?: 0f) }

            val downloads = container.downloadRepository
            val needsFetch = downloads.readableFile(book) == null
            val size = book.sizeBytes
            if (needsFetch && downloads.wouldUseMeteredNetwork() && (size == null || size > METERED_PROMPT_BYTES)) {
                stateFlow.update { it.copy(phase = Phase.ConfirmMeteredDownload(size)) }
                return@launch
            }
            fetchAndOpen(book)
        }
    }

    private suspend fun fetchAndOpen(book: Book) {
        val format = book.format ?: return
        try {
            stateFlow.update { it.copy(phase = Phase.Preparing("Downloading", null)) }
            val file = container.downloadRepository.fetchReadable(book) { read, total ->
                val fraction = total?.let { (read.toFloat() / it).coerceIn(0f, 1f) }
                stateFlow.update { it.copy(phase = Phase.Preparing("Downloading", fraction)) }
            }
            val content = open(book, format, file)
            opened = when (content) {
                is ReaderContent.Epub -> content.publication
                is ReaderContent.Pdf -> content.document
                is ReaderContent.Comic -> content.pages
            }
            stateFlow.update { it.copy(content = content, phase = Phase.Ready) }
        } catch (e: IOException) {
            Log.w(TAG, "Could not open ${book.title}", e)
            stateFlow.update { it.copy(phase = Phase.Failed(e.message ?: "Could not open this book")) }
        } catch (e: SecurityException) {
            // PdfRenderer refuses password-protected documents this way.
            stateFlow.update { it.copy(phase = Phase.Failed("This PDF is password protected")) }
        }
    }

    private suspend fun open(book: Book, format: ReadingFormat, file: File): ReaderContent = withContext(Dispatchers.IO) {
        when (format) {
            ReadingFormat.EPUB -> ReaderContent.Epub(EpubPublication.open(file))
            ReadingFormat.PDF -> ReaderContent.Pdf(PdfDocument(file))
            ReadingFormat.CBZ, ReadingFormat.CBR -> {
                val archive = ComicArchives.open(file, container.downloadRepository.unpackedComicDir(book.id)) { fraction ->
                    stateFlow.update { it.copy(phase = Phase.Preparing("Unpacking", fraction)) }
                }
                ReaderContent.Comic(ComicPages(archive))
            }
        }
    }

    private fun percent(progression: Float): String = "${(progression * 100).toInt()}%"

    private companion object {
        const val TAG = "ReaderViewModel"
        const val SAVE_DELAY_MS = 1_500L
        const val SYNC_TIMEOUT_MS = 4_000L

        /** Small books are fetched without asking even on mobile data; an ebook is usually well under this. */
        const val METERED_PROMPT_BYTES = 15_000_000L
    }
}
