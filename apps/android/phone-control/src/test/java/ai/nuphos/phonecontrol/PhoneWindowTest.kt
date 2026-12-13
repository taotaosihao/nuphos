package ai.nuphos.phonecontrol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneWindowTest {
    @Test fun scalesLongEdgeWithoutStretchingOrEnlarging() {
        assertEquals(648 to 1440, scaledWindow(1080, 2400))
        assertEquals(1440 to 648, scaledWindow(2400, 1080))
        assertEquals(720 to 1080, scaledWindow(720, 1080))
    }

    @Test fun mapsRecognizedTextToTheActiveWindowOffset() {
        val area = ScreenArea(left = 20, top = 100, width = 1080, height = 2400)
        assertEquals(560 to 1300, area.imagePoint(x = 324, y = 720, imageWidth = 648, imageHeight = 1440))
        assertNull(area.imagePoint(x = 324, y = 720, imageWidth = 648, imageHeight = 1430))
        assertNull(area.imagePoint(x = 648, y = 720, imageWidth = 648, imageHeight = 1440))
    }
}
