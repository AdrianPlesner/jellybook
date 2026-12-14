package dk.azp.jellybook.data.reading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageColorsTest {

    @Test
    fun recolourTurnsPaperIntoTheBackgroundAndInkIntoTheText() {
        val text = 0xFFA89A86
        val background = 0xFF000000
        val matrix = PageColors.recolor(text, background)

        assertEquals(background, PageColors.apply(matrix, 0xFFFFFFFF))
        assertEquals(text, PageColors.apply(matrix, 0xFF000000))
    }

    @Test
    fun recolourBlendsGreysBetweenTheTwo() {
        val matrix = PageColors.recolor(0xFFFFFFFF, 0xFF000000)
        val mid = PageColors.apply(matrix, 0xFF808080)
        val red = (mid shr 16) and 0xFF

        assertTrue("got $red", red in 120..135)
    }

    @Test
    fun dimDarkensWithoutChangingHue() {
        val dimmed = PageColors.apply(PageColors.dim(0.5f), 0xFFC86432)

        assertEquals(0xFF643219, dimmed)
    }
}
