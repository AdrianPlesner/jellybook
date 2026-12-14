package dk.azp.jellybook.data.reading.comic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelDetectorTest {

    @Test
    fun gridIsReadRowByRowLeftToRight() {
        val page = Page(300, 450)
        // Two rows of two panels, then one wide panel.
        page.panel(10, 10, 145, 150)
        page.panel(155, 10, 290, 150)
        page.panel(10, 160, 145, 300)
        page.panel(155, 160, 290, 300)
        page.panel(10, 310, 290, 440)

        val panels = PanelDetector.detect(page.luma, page.width, page.height)

        assertEquals(5, panels.size)
        assertCentre(panels[0], 0.26f, 0.18f)
        assertCentre(panels[1], 0.74f, 0.18f)
        assertCentre(panels[2], 0.26f, 0.51f)
        assertCentre(panels[3], 0.74f, 0.51f)
        assertCentre(panels[4], 0.5f, 0.83f)
    }

    @Test
    fun mangaRowsAreReadRightToLeft() {
        val page = Page(300, 300)
        page.panel(10, 10, 145, 290)
        page.panel(155, 10, 290, 290)

        val panels = PanelDetector.detect(page.luma, page.width, page.height, rightToLeft = true)

        assertEquals(2, panels.size)
        assertTrue(panels[0].left > panels[1].left)
    }

    @Test
    fun aTallPanelBesideAStackReadsTheTallOneFirst() {
        val page = Page(300, 300)
        page.panel(10, 10, 140, 290)
        page.panel(150, 10, 290, 140)
        page.panel(150, 150, 290, 290)

        val panels = PanelDetector.detect(page.luma, page.width, page.height)

        assertEquals(3, panels.size)
        assertCentre(panels[0], 0.25f, 0.5f)
        assertCentre(panels[1], 0.73f, 0.25f)
        assertCentre(panels[2], 0.73f, 0.73f)
    }

    @Test
    fun blackGuttersWorkToo() {
        val page = Page(300, 300, paper = 0)
        page.panel(10, 10, 290, 145, ink = 230)
        page.panel(10, 155, 290, 290, ink = 230)

        assertEquals(2, PanelDetector.detect(page.luma, page.width, page.height).size)
    }

    @Test
    fun aPageNumberIsNotAPanel() {
        val page = Page(300, 450)
        page.panel(10, 10, 290, 200)
        page.panel(10, 210, 290, 420)
        page.panel(145, 432, 155, 442)

        assertEquals(2, PanelDetector.detect(page.luma, page.width, page.height).size)
    }

    @Test
    fun aSplashPageIsOnePanelCoveringThePage() {
        val page = Page(300, 450)
        page.panel(0, 0, 300, 450)

        assertEquals(listOf(PanelRect.WHOLE_PAGE), PanelDetector.detect(page.luma, page.width, page.height))
    }

    @Test
    fun aBlankPageIsShownWhole() {
        val page = Page(200, 300)

        assertEquals(listOf(PanelRect.WHOLE_PAGE), PanelDetector.detect(page.luma, page.width, page.height))
    }

    private fun assertCentre(panel: PanelRect, x: Float, y: Float) {
        assertEquals("centre x of $panel", x, (panel.left + panel.right) / 2, 0.03f)
        assertEquals("centre y of $panel", y, (panel.top + panel.bottom) / 2, 0.03f)
    }

    /** A synthetic page: plain paper with bordered, textured panels drawn on it. */
    private class Page(val width: Int, val height: Int, paper: Int = 255) {
        val luma = IntArray(width * height) { paper }

        fun panel(left: Int, top: Int, right: Int, bottom: Int, ink: Int = 20) {
            for (y in top until bottom) {
                for (x in left until right) {
                    val border = x < left + 2 || x >= right - 2 || y < top + 2 || y >= bottom - 2
                    // Art inside a panel is mostly mid tones with some paper-coloured highlights, like a real drawing.
                    val art = if ((x * 7 + y * 13) % 11 == 0) luma[y * width + x] else 128
                    luma[y * width + x] = if (border) ink else art
                }
            }
        }
    }
}
