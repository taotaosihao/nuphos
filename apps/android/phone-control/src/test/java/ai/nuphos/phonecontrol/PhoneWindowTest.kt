package ai.nuphos.phonecontrol

import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneWindowTest {
    @Test fun scalesLongEdgeWithoutStretchingOrEnlarging() {
        assertEquals(648 to 1440, scaledWindow(1080, 2400))
        assertEquals(1440 to 648, scaledWindow(2400, 1080))
        assertEquals(720 to 1080, scaledWindow(720, 1080))
    }
}
