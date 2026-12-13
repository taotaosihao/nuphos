package ai.nuphos.phonecontrol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenWheelTest {
    @Test fun normalizesWholeNumberLabelsAcrossNativeFormats() {
        assertEquals(7L, wheelNumber("07"))
        assertEquals(7L, wheelNumber("０７"))
        assertEquals(-7L, wheelNumber("−٧"))
        assertNull(wheelNumber("07 hours"))
        assertNull(wheelNumber("2026年"))
        assertNull(wheelNumber(""))
    }
}
