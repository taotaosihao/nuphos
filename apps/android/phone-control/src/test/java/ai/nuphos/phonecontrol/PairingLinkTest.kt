package ai.nuphos.phonecontrol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PairingLinkTest {
    private val token = "nbj_" + "a".repeat(43)
    private fun link(server: String) = "nuphos-phone://pair?server=$server#$token"

    @Test fun desktopLinkPreservesTheServerAndOneTimeCode() {
        val parsed = checkNotNull(PairingLink.parse(link("https%3A%2F%2Fexample.org%3A8443")))
        assertEquals("https://example.org:8443/", parsed.server.toString())
        assertEquals(token, parsed.token)
    }

    @Test fun requiresAnOriginAndAJoinCode() {
        for (bad in listOf("http://example.org", "https://example.org/path", "https://user@example.org", "https://example.org?x")) {
            assertNull(PairingLink.parse(link(bad)))
        }
        assertNull(PairingLink.parse(link("https://example.org").replace("nbj_", "nbx_")))
        assertNull(PairingLink.parse(link("http://127.0.0.1:7777"), debug = false))
    }
}
