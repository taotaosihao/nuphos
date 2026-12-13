package ai.nuphos.phonecontrol

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneCallsTest {
    @Test fun duplicateCallsAreRejectedEvenAfterAnInterveningCall() {
        val calls = PhoneCalls()
        assertTrue(calls.accept("click-1"))
        assertTrue(calls.accept("read-2"))
        assertFalse(calls.accept("click-1"))
        assertFalse(calls.accept(""))
        assertTrue(calls.accept("click-3"))
    }
}
