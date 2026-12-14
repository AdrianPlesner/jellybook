package dk.azp.jellybook.ui.reader

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Color
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dk.azp.jellybook.data.reading.ReaderBrightness
import kotlinx.coroutines.delay

/**
 * The reader's controls are always dark, whatever the system theme, so opening the settings at night does not light up
 * the room. Surfaces are near black and text is a muted grey.
 */
private val ReaderColors = darkColorScheme(
    primary = Color(0xFFB8A58A),
    onPrimary = Color(0xFF1A1410),
    primaryContainer = Color(0xFF2E2820),
    onPrimaryContainer = Color(0xFFD8C8B0),
    secondaryContainer = Color(0xFF26231F),
    onSecondaryContainer = Color(0xFFC8BCAA),
    background = Color.Black,
    onBackground = Color(0xFFA8A8A8),
    surface = Color(0xFF0E0E0E),
    onSurface = Color(0xFFB0B0B0),
    surfaceVariant = Color(0xFF1C1C1C),
    onSurfaceVariant = Color(0xFF8C8C8C),
    surfaceContainerLow = Color(0xFF101010),
    surfaceContainer = Color(0xFF141414),
    surfaceContainerHigh = Color(0xFF181818),
    surfaceContainerHighest = Color(0xFF1E1E1E),
    outline = Color(0xFF4A4A4A),
    outlineVariant = Color(0xFF2A2A2A),
    scrim = Color.Black,
)

@Composable
fun ReaderTheme(content: @Composable () -> Unit) {
    // The reader's chrome is drawn straight over the page rather than inside a Surface, so the content colour has to be
    // set here; Compose's default is black, which would make the title and icons vanish into the dark bar.
    MaterialTheme(colorScheme = ReaderColors) {
        CompositionLocalProvider(LocalContentColor provides ReaderColors.onSurface, content = content)
    }
}

/**
 * Takes over the window while a book is open: hides the system bars, applies the reader's brightness (including the
 * below-minimum veil, which [ReaderBrightnessVeil] draws), and keeps the screen awake while the reader is being used.
 * Everything is put back when the reader closes.
 *
 * [lastActivityMs] moves whenever the reader turns a page or is touched. The screen stays on for [keepAwakeMs] after
 * that, so falling asleep over a book does not leave the screen lit all night.
 */
@Composable
fun ReaderWindowEffects(brightness: Float?, keepScreenOn: Boolean, lastActivityMs: Long, keepAwakeMs: Long = KEEP_AWAKE_MS) {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val lightStatusBars = controller.isAppearanceLightStatusBars
        val lightNavigationBars = controller.isAppearanceLightNavigationBars
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.isAppearanceLightStatusBars = lightStatusBars
            controller.isAppearanceLightNavigationBars = lightNavigationBars
            window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    LaunchedEffect(window, brightness) {
        window.attributes = window.attributes.apply {
            screenBrightness = brightness?.let(ReaderBrightness::windowBrightness) ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }
    LaunchedEffect(window, keepScreenOn, lastActivityMs) {
        if (!keepScreenOn) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            return@LaunchedEffect
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        delay(keepAwakeMs)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}

const val KEEP_AWAKE_MS = 10 * 60_000L
