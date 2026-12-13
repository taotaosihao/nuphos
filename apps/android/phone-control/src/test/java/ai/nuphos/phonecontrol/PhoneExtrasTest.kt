package ai.nuphos.phonecontrol

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneExtrasTest {
    @Test fun browserOnlyNavigatesToWebOrigins() {
        assertTrue(webAddress("https://example.org/a?q=1#section"))
        for (url in listOf("https://", "http://example.org", "https://user@example.org", "https://example.org\\@evil.test",
            "file:///etc/hosts", "javascript:alert(1)", "content://files/secret", "https://example.org/" + "a".repeat(4096))) {
            assertFalse(webAddress(url))
        }
    }

    @Test fun systemAndBrowserDispatchLeaveUiAndFilesToOtherHandlers() {
        for (tool in listOf("device_status", "app_guide", "app_note", "browser_read", "notification_open", "media_control")) {
            assertTrue(PhoneExtras.handles(tool))
        }
        for (tool in listOf("screen_read", "app_list", "file_read", "notification_read")) {
            assertFalse(PhoneExtras.handles(tool))
        }
    }
}
