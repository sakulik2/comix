package xyz.sakulik.comic.model.loader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfResourceLimitsTest {

    @Test
    fun renderSize_fitsTargetWidthForRegularPage() {
        // A4 595x842pt on a 1080px wide phone
        val size = PdfResourceLimits.renderSize(595, 842, 1080)!!
        assertEquals(1080, size.width)
        assertEquals(1528, size.height)
    }

    @Test
    fun renderSize_capsUpscaleAtFourTimes() {
        val size = PdfResourceLimits.renderSize(100, 150, 1080)!!
        assertEquals(400, size.width)
        assertEquals(600, size.height)
    }

    @Test
    fun renderSize_downscalesOversizedPageToTargetWidth() {
        // Scanned PDFs often declare page sizes in the thousands of points
        val size = PdfResourceLimits.renderSize(5000, 7000, 1080)!!
        assertEquals(1080, size.width)
        assertEquals(1512, size.height)
    }

    @Test
    fun renderSize_neverExceedsPixelLimit() {
        val size = PdfResourceLimits.renderSize(3000, 3000, 20_000)!!
        assertTrue(size.width.toLong() * size.height <= PdfResourceLimits.MAX_RENDER_PIXELS)
        assertEquals(size.width, size.height)
    }

    @Test
    fun renderSize_returnsNullForInvalidDimensions() {
        assertNull(PdfResourceLimits.renderSize(0, 842, 1080))
        assertNull(PdfResourceLimits.renderSize(595, -1, 1080))
        assertNull(PdfResourceLimits.renderSize(595, 842, 0))
    }

    @Test
    fun renderSize_returnsNullWhenPageCollapsesBelowOnePixel() {
        assertNull(PdfResourceLimits.renderSize(1, 100_000_000, 1080))
    }
}
