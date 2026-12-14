package dk.azp.jellybook.ui.reader.epub

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color as AndroidColor
import android.util.Log
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import dk.azp.jellybook.data.reading.ReaderFont
import dk.azp.jellybook.data.reading.ReaderSettings
import dk.azp.jellybook.data.reading.epub.EpubPublication
import dk.azp.jellybook.ui.reader.TapZone
import java.io.ByteArrayInputStream
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A spot in an EPUB: a chapter of the reading order and how far into it, from 0 to 1. */
@Serializable
data class EpubLocator(val index: Int, val progression: Float, val fragment: String? = null)

/** What the reader reports after every move: where the visible text starts, and where it ends. */
@Serializable
data class EpubLocation(val index: Int, val progression: Float, val endIndex: Int, val endProgression: Float)

/** Room the page leaves free at the top and bottom, in pixels, so text never sits under a camera cutout or the footer. */
data class EpubInsets(val topPx: Int, val bottomPx: Int)

/** Lets the screen around the reader turn pages and jump to chapters. */
class EpubController {

    internal var webView: WebView? = null
    internal var ready = false

    fun next() = run("jb.next()")

    fun previous() = run("jb.prev()")

    fun goTo(index: Int, progression: Float, fragment: String? = null) {
        val fragmentArg = fragment?.let { JsonPrimitive(it).toString() } ?: "null"
        run("jb.goTo($index, $progression, $fragmentArg)")
    }

    private fun run(script: String) {
        if (ready) webView?.evaluateJavascript(script, null)
    }
}

/**
 * Shows an EPUB in a web view, either as pages or as one continuous scroll through the whole book. The page never loads
 * anything from the network: every request is answered from the book's archive or from the reader's own assets.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun EpubReader(
    publication: EpubPublication,
    settings: ReaderSettings,
    start: EpubLocator?,
    insets: EpubInsets,
    controller: EpubController,
    onLocation: (EpubLocation) -> Unit,
    onTap: (TapZone) -> Unit,
    onSwipe: (forward: Boolean) -> Unit,
    onError: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val currentOnLocation by rememberUpdatedState(onLocation)
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnSwipe by rememberUpdatedState(onSwipe)
    val currentOnError by rememberUpdatedState(onError)
    var ready by remember { mutableStateOf(false) }
    // What the page was last laid out with, so a settings change re-flows the book but opening it does not do so twice.
    var applied by remember { mutableStateOf<Pair<JsonObject, Boolean>?>(null) }
    val readerSettings = jsSettings(settings, insets, density.density)
    val currentSettings by rememberUpdatedState(readerSettings)
    val currentScroll by rememberUpdatedState(settings.ebookScroll)

    AndroidView(
        modifier = modifier.fillMaxSize(),
        factory = { context ->
            createWebView(context, publication, settings).apply {
                val bridge = Bridge(
                    view = this,
                    onReady = {
                        ready = true
                        controller.ready = true
                    },
                    onLocation = { currentOnLocation(it) },
                    onTap = { currentOnTap(it) },
                    onSwipe = { currentOnSwipe(it) },
                    onError = { currentOnError(it) },
                )
                addJavascriptInterface(bridge, BRIDGE_NAME)
                webViewClient = ReaderWebViewClient(publication) { view ->
                    val config = buildJsonObject {
                        put("spine", JsonArray(publication.spine.map { JsonPrimitive(it.path) }))
                        put("settings", currentSettings)
                        put("scroll", currentScroll)
                        put(
                            "start",
                            buildJsonObject {
                                put("index", start?.index ?: 0)
                                put("progression", start?.progression ?: 0f)
                                put("fragment", start?.fragment?.let(::JsonPrimitive) ?: JsonNull)
                            },
                        )
                    }
                    applied = currentSettings to currentScroll
                    view.evaluateJavascript("jb.init($config)", null)
                }
                controller.webView = this
                loadUrl(READER_URL)
            }
        },
    )

    // Settings changes after the first layout re-flow the book in place, keeping the reading position.
    LaunchedEffect(readerSettings, settings.ebookScroll, ready) {
        val wanted = readerSettings to settings.ebookScroll
        if (!ready || applied == wanted) return@LaunchedEffect
        // Dragging a slider changes the settings many times a second; only the value it settles on is laid out.
        delay(SETTINGS_SETTLE_MS)
        applied = wanted
        controller.webView?.setBackgroundColor(settings.backgroundColor.toInt())
        controller.webView?.evaluateJavascript("jb.applySettings($readerSettings, ${settings.ebookScroll})", null)
    }

    DisposableEffect(controller) {
        onDispose {
            controller.ready = false
            controller.webView?.let { view ->
                view.removeJavascriptInterface(BRIDGE_NAME)
                view.stopLoading()
                view.destroy()
            }
            controller.webView = null
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun createWebView(context: Context, publication: EpubPublication, settings: ReaderSettings): WebView =
    WebView(context).apply {
        // Painted before the first byte of the book arrives, so opening a book in the dark never flashes white.
        setBackgroundColor(settings.backgroundColor.toInt())
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        isHapticFeedbackEnabled = false
        with(this.settings) {
            javaScriptEnabled = true
            domStorageEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            textZoom = 100
            mediaPlaybackRequiresUserGesture = true
            setGeolocationEnabled(false)
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
        }
        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                Log.d(TAG, "${consoleMessage.message()} (${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})")
                return true
            }
        }
        contentDescription = publication.title
    }

private class ReaderWebViewClient(
    private val publication: EpubPublication,
    private val onReaderLoaded: (WebView) -> Unit,
) : WebViewClient() {

    private var initialized = false

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
        val url = request.url
        if (url.scheme != "https" || url.host != HOST) return blocked()
        val path = url.path?.trimStart('/') ?: return notFound()
        return try {
            if (path.startsWith(ASSET_PREFIX)) {
                val name = path.removePrefix(ASSET_PREFIX)
                if (name !in READER_ASSETS) return notFound()
                val stream = view.context.assets.open("reader/$name")
                WebResourceResponse(assetMediaType(name), "utf-8", stream)
            } else {
                val stream = publication.open(path) ?: return notFound()
                val mediaType = publication.mediaType(path)
                val encoding = if (mediaType.startsWith("text/") || mediaType.contains("xml")) "utf-8" else null
                WebResourceResponse(mediaType, encoding, stream)
            }
        } catch (e: IOException) {
            Log.w(TAG, "Could not serve $path", e)
            notFound()
        }
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

    override fun onPageFinished(view: WebView, url: String) {
        if (initialized || url != READER_URL) return
        initialized = true
        onReaderLoaded(view)
    }

    private fun notFound() = WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private fun blocked() = WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private fun assetMediaType(name: String): String = when (name.substringAfterLast('.')) {
        "html" -> "text/html"
        "css" -> "text/css"
        "js" -> "text/javascript"
        else -> "application/octet-stream"
    }
}

/** Calls from the page arrive on a binder thread; each is handed to the main thread before it reaches the app. */
private class Bridge(
    private val view: View,
    private val onReady: () -> Unit,
    private val onLocation: (EpubLocation) -> Unit,
    private val onTap: (TapZone) -> Unit,
    private val onSwipe: (forward: Boolean) -> Unit,
    private val onError: (String) -> Unit,
) {

    private val json = Json { ignoreUnknownKeys = true }

    @JavascriptInterface
    fun onReady() {
        view.post { onReady.invoke() }
    }

    @JavascriptInterface
    fun onLocation(raw: String) {
        val location = runCatching { json.decodeFromString(EpubLocation.serializer(), raw) }.getOrNull() ?: return
        view.post { onLocation.invoke(location) }
    }

    @JavascriptInterface
    fun onTap(zone: String) {
        val tapZone = when (zone) {
            "left" -> TapZone.LEFT
            "right" -> TapZone.RIGHT
            else -> TapZone.CENTER
        }
        view.post { onTap.invoke(tapZone) }
    }

    /** A swipe towards the left reveals the next page. */
    @JavascriptInterface
    fun onSwipe(direction: String) {
        view.post { onSwipe.invoke(direction == "left") }
    }

    @JavascriptInterface
    fun onError(message: String) {
        Log.e(TAG, "Reader script failed: $message")
        view.post { onError.invoke(message) }
    }

    @JavascriptInterface
    fun log(message: String) {
        Log.d(TAG, message)
    }
}

/** The reader script's settings object: sizes in CSS pixels and colours as CSS strings. */
private fun jsSettings(settings: ReaderSettings, insets: EpubInsets, density: Float) = buildJsonObject {
    val text = settings.textColor.toInt()
    val background = settings.backgroundColor.toInt()
    put("fontSizePx", BASE_FONT_SIZE_PX * settings.fontScale / 100f)
    put("lineHeight", settings.lineHeight)
    put("fontFamily", fontFamilyCss(settings.font)?.let(::JsonPrimitive) ?: JsonNull)
    put("textColor", cssColor(text))
    put("backgroundColor", cssColor(background))
    put("linkColor", cssColor(blend(text, background, 0.15f)))
    put("ruleColor", cssColor(blend(text, background, 0.6f)))
    put("selectionColor", cssColor(blend(text, background, 0.65f)))
    put("darkBackground", luminance(background) < 0.5f)
    put("marginPx", settings.marginDp.toFloat())
    put("topPx", (insets.topPx / density).coerceAtLeast(MIN_VERTICAL_PADDING_PX))
    put("bottomPx", (insets.bottomPx / density).coerceAtLeast(MIN_VERTICAL_PADDING_PX))
    put("dimImages", settings.dimImages)
}

private fun fontFamilyCss(font: ReaderFont): String? = when (font) {
    ReaderFont.ORIGINAL -> null
    ReaderFont.SERIF -> "'Noto Serif', Georgia, serif"
    ReaderFont.SANS -> "Roboto, 'Noto Sans', sans-serif"
}

private fun cssColor(argb: Int): String =
    String.format("#%02x%02x%02x", AndroidColor.red(argb), AndroidColor.green(argb), AndroidColor.blue(argb))

/** Mixes [fraction] of [other] into [color]. */
private fun blend(color: Int, other: Int, fraction: Float): Int {
    fun channel(a: Int, b: Int) = (a + (b - a) * fraction).toInt().coerceIn(0, 255)
    return AndroidColor.rgb(
        channel(AndroidColor.red(color), AndroidColor.red(other)),
        channel(AndroidColor.green(color), AndroidColor.green(other)),
        channel(AndroidColor.blue(color), AndroidColor.blue(other)),
    )
}

private fun luminance(color: Int): Float =
    (0.2126f * AndroidColor.red(color) + 0.7152f * AndroidColor.green(color) + 0.0722f * AndroidColor.blue(color)) / 255f

private const val TAG = "EpubReader"
private const val HOST = "book.jellybook.invalid"
private const val ASSET_PREFIX = "__jellybook__/"
private const val READER_URL = "https://$HOST/${ASSET_PREFIX}reader.html"
private const val BRIDGE_NAME = "JellybookBridge"
private val READER_ASSETS = setOf("reader.html", "reader.css", "reader.js")
private const val BASE_FONT_SIZE_PX = 17f
private const val MIN_VERTICAL_PADDING_PX = 16f
private const val SETTINGS_SETTLE_MS = 300L
