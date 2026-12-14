package dk.azp.jellybook.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.TextDecrease
import androidx.compose.material.icons.filled.TextIncrease
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dk.azp.jellybook.data.model.ReadingFormat
import dk.azp.jellybook.data.reading.ComicMode
import dk.azp.jellybook.data.reading.ReaderFont
import dk.azp.jellybook.data.reading.ReaderSettings
import kotlin.math.roundToInt

/** A pairing of text and page colour, for setting both with one tap. */
private data class ColorTheme(val name: String, val text: Long, val background: Long)

private val THEMES = listOf(
    ColorTheme("Night", ReaderSettings.DEFAULT_TEXT_COLOR, ReaderSettings.DEFAULT_BACKGROUND_COLOR),
    // Red light disturbs dark-adapted eyes least.
    ColorTheme("Red", 0xFFA8463A, 0xFF000000),
    ColorTheme("Grey", 0xFF808080, 0xFF000000),
    ColorTheme("Dusk", 0xFFC2B49E, 0xFF191613),
    ColorTheme("Sepia", 0xFF5B4636, 0xFFF1E6CF),
    ColorTheme("Day", 0xFF1E1E1E, 0xFFFAFAFA),
)

private val TEXT_COLORS = listOf(
    0xFFA89A86, 0xFFC2B49E, 0xFFA8463A, 0xFFC27A3E, 0xFF808080, 0xFFBDBDBD, 0xFF7E9A78, 0xFF7088A8, 0xFF5B4636, 0xFF1E1E1E,
)

private val BACKGROUND_COLORS = listOf(
    0xFF000000, 0xFF0C0C0C, 0xFF191613, 0xFF0E1216, 0xFF0F140F, 0xFF262626, 0xFFF1E6CF, 0xFFFAFAFA,
)

/** Everything a reader can be tuned with, showing only what applies to the open book's format. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderSettingsSheet(
    format: ReadingFormat,
    settings: ReaderSettings,
    onChange: ((ReaderSettings) -> ReaderSettings) -> Unit,
    onRemoveDownload: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        ) {
            BrightnessSection(settings, onChange)
            Divider()
            when {
                format == ReadingFormat.EPUB -> EpubSection(settings, onChange)
                format == ReadingFormat.PDF -> PdfSection(settings, onChange)
                format.isComic -> ComicSection(settings, onChange)
            }
            Divider()
            SwitchRow("Volume keys turn pages", settings.volumeKeysTurnPages) { on -> onChange { it.copy(volumeKeysTurnPages = on) } }
            SwitchRow(
                "Keep the screen on",
                settings.keepScreenOn,
                detail = "Turns off after ${KEEP_AWAKE_MS / 60_000} minutes without reading",
            ) { on -> onChange { it.copy(keepScreenOn = on) } }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onRemoveDownload) {
                Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Remove from this device")
            }
        }
    }
}

@Composable
private fun BrightnessSection(settings: ReaderSettings, onChange: ((ReaderSettings) -> ReaderSettings) -> Unit) {
    Heading("Brightness")
    SwitchRow("Use the system brightness", settings.brightness == null) { useSystem ->
        onChange { it.copy(brightness = if (useSystem) null else DEFAULT_READER_BRIGHTNESS) }
    }
    val level = settings.brightness
    if (level != null) {
        Slider(value = level, onValueChange = { value -> onChange { it.copy(brightness = value) } })
        Text(
            "The low end dims below the screen's own minimum.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun EpubSection(settings: ReaderSettings, onChange: ((ReaderSettings) -> ReaderSettings) -> Unit) {
    Heading("Text size")
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onChange { it.copy(fontScale = (it.fontScale - FONT_STEP).coerceAtLeast(ReaderSettings.MIN_FONT_SCALE)) } }) {
            Icon(Icons.Filled.TextDecrease, contentDescription = "Smaller text")
        }
        Slider(
            value = settings.fontScale.toFloat(),
            onValueChange = { value -> onChange { it.copy(fontScale = (value / FONT_STEP).roundToInt() * FONT_STEP) } },
            valueRange = ReaderSettings.MIN_FONT_SCALE.toFloat()..ReaderSettings.MAX_FONT_SCALE.toFloat(),
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = { onChange { it.copy(fontScale = (it.fontScale + FONT_STEP).coerceAtMost(ReaderSettings.MAX_FONT_SCALE)) } }) {
            Icon(Icons.Filled.TextIncrease, contentDescription = "Larger text")
        }
        Text("${settings.fontScale}%", style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(48.dp))
    }
    Heading("Font")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ReaderFont.entries.forEach { font ->
            FilterChip(selected = settings.font == font, onClick = { onChange { it.copy(font = font) } }, label = { Text(font.label) })
        }
    }
    Heading("Line spacing")
    Slider(
        value = settings.lineHeight,
        onValueChange = { value -> onChange { it.copy(lineHeight = (value * 20).roundToInt() / 20f) } },
        valueRange = 1.1f..2.2f,
    )
    Heading("Margins")
    Slider(
        value = settings.marginDp.toFloat(),
        onValueChange = { value -> onChange { it.copy(marginDp = value.roundToInt()) } },
        valueRange = 4f..64f,
    )
    ColorSections(settings, onChange)
    Divider()
    Heading("Layout")
    SwitchRow("Infinite scroll", settings.ebookScroll, detail = "One continuous page through the whole book") { on ->
        onChange { it.copy(ebookScroll = on) }
    }
    SwitchRow("Dim pictures", settings.dimImages) { on -> onChange { it.copy(dimImages = on) } }
}

@Composable
private fun PdfSection(settings: ReaderSettings, onChange: ((ReaderSettings) -> ReaderSettings) -> Unit) {
    Heading("Layout")
    SwitchRow("Continuous scroll", settings.pdfScroll, detail = "Off turns pages sideways instead") { on ->
        onChange { it.copy(pdfScroll = on) }
    }
    SwitchRow("Recolour pages", settings.pdfRecolor, detail = "Paints pages in the colours below instead of black on white") { on ->
        onChange { it.copy(pdfRecolor = on) }
    }
    if (settings.pdfRecolor) ColorSections(settings, onChange)
}

@Composable
private fun ComicSection(settings: ReaderSettings, onChange: ((ReaderSettings) -> ReaderSettings) -> Unit) {
    Heading("Reading mode")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ComicMode.entries.forEach { mode ->
            FilterChip(selected = settings.comicMode == mode, onClick = { onChange { it.copy(comicMode = mode) } }, label = { Text(mode.label) })
        }
    }
    if (settings.comicMode == ComicMode.PANEL) {
        Text(
            "Tap the right edge for the next panel. Pages the app cannot divide are shown whole.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    SwitchRow("Right to left (manga)", settings.comicRightToLeft) { on -> onChange { it.copy(comicRightToLeft = on) } }
    Heading("Dim pages")
    Slider(value = settings.comicDim, onValueChange = { value -> onChange { it.copy(comicDim = value) } }, valueRange = 0f..0.7f)
}

@Composable
private fun ColorSections(settings: ReaderSettings, onChange: ((ReaderSettings) -> ReaderSettings) -> Unit) {
    Heading("Theme")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        THEMES.forEach { theme ->
            val selected = settings.textColor == theme.text && settings.backgroundColor == theme.background
            ThemeSample(theme, selected) { onChange { it.copy(textColor = theme.text, backgroundColor = theme.background) } }
        }
    }
    Heading("Text colour")
    Swatches(TEXT_COLORS, settings.textColor) { color -> onChange { it.copy(textColor = color) } }
    Heading("Background colour")
    Swatches(BACKGROUND_COLORS, settings.backgroundColor) { color -> onChange { it.copy(backgroundColor = color) } }
}

@Composable
private fun ThemeSample(theme: ColorTheme, selected: Boolean, onClick: () -> Unit) {
    Surface(
        color = Color(theme.background),
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .border(
                if (selected) 2.dp else 1.dp,
                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                RoundedCornerShape(8.dp)
            )
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.RadioButton, onClick = onClick),
    ) {
        Text(theme.name, color = Color(theme.text), modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp), fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun Swatches(colors: List<Long>, selected: Long, onSelect: (Long) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        colors.forEach { color ->
            val isSelected = color == selected
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .border(
                        if (isSelected) 2.dp else 1.dp,
                        if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        CircleShape
                    )
                    .clickable(role = Role.RadioButton) { onSelect(color) },
            ) {
                Box(Modifier.size(28.dp).clip(CircleShape).background(Color(color)))
                if (isSelected) {
                    val luminance = 0.299f * Color(color).red + 0.587f * Color(color).green + 0.114f * Color(color).blue
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = "Selected",
                        tint = if (luminance > 0.5f) Color.Black else Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, detail: String? = null, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Switch) { onChange(!checked) }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Heading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 14.dp, bottom = 6.dp),
    )
}

@Composable
private fun Divider() {
    HorizontalDivider(Modifier.padding(top = 14.dp))
}

private const val FONT_STEP = 5
private const val DEFAULT_READER_BRIGHTNESS = 0.35f
