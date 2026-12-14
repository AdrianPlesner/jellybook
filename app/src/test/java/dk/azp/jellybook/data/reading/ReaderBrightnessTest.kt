package dk.azp.jellybook.data.reading

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderBrightnessTest {

    @Test
    fun topOfTheRangeDrivesTheBacklight() {
        assertEquals(1f, ReaderBrightness.windowBrightness(1f), 0.0001f)
        assertEquals(0.5f, ReaderBrightness.windowBrightness(ReaderBrightness.VEIL_RANGE + (1f - ReaderBrightness.VEIL_RANGE) / 2), 0.0001f)
        assertEquals(0f, ReaderBrightness.veilAlpha(0.6f), 0.0001f)
    }

    @Test
    fun bottomOfTheRangeHoldsTheBacklightAtMinimumAndVeilsTheScreen() {
        assertEquals(ReaderBrightness.MIN_WINDOW_BRIGHTNESS, ReaderBrightness.windowBrightness(0f), 0.0001f)
        assertEquals(ReaderBrightness.MIN_WINDOW_BRIGHTNESS, ReaderBrightness.windowBrightness(ReaderBrightness.VEIL_RANGE / 2), 0.0001f)
        assertEquals(ReaderBrightness.MAX_VEIL_ALPHA, ReaderBrightness.veilAlpha(0f), 0.0001f)
        assertEquals(ReaderBrightness.MAX_VEIL_ALPHA / 2, ReaderBrightness.veilAlpha(ReaderBrightness.VEIL_RANGE / 2), 0.0001f)
        assertEquals(0f, ReaderBrightness.veilAlpha(ReaderBrightness.VEIL_RANGE), 0.0001f)
    }
}
