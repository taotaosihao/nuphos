package ai.nuphos.phonecontrol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneDisplayStateTest {
    @Test fun unattendedUiRequiresVerifiedVirtualDisplay() {
        assertNull(PhoneDisplayState.Main.uiRefusal(unattended = false, reading = false))
        assertEquals("unattended_ui_unavailable", PhoneDisplayState.Main.uiRefusal(unattended = true, reading = false))
        val virtual = PhoneDisplayState.Virtual(hasTask = true)
        assertEquals("unattended_ui_unavailable", virtual.uiRefusal(unattended = true, reading = true))
        assertNull(virtual.copy(isolationVerified = true).uiRefusal(unattended = true, reading = true))
    }

    @Test fun failedVirtualDisplayDoesNotFallBackToMain() {
        val lost = PhoneDisplayState.Unavailable("virtual_display_lost")
        assertEquals("unavailable", lost.screen)
        assertEquals("virtual_display_lost", lost.uiRefusal(unattended = false, reading = true))
        assertEquals("virtual_display_starting", PhoneDisplayState.Starting.uiRefusal(unattended = false, reading = false))
    }

    @Test fun takeoverAndReturnRemainPausedUntilVerifiedAndRead() {
        val moving = PhoneDisplayState.Manual(onMain = false, move = PhoneDisplayState.Move.TO_MAIN)
        assertEquals("manual_control", moving.uiRefusal(unattended = false, reading = true))
        assertNull(moving.handoff)
        val failedReturn = PhoneDisplayState.Manual(onMain = true, error = "virtual_display_move_failed")
        assertEquals("manual_control", failedReturn.uiRefusal(unattended = false, reading = false))
        assertEquals(PhoneDisplayState.Move.TO_VIRTUAL, failedReturn.handoff)
        val returned = PhoneDisplayState.Virtual(hasTask = true, readRequired = true, isolationVerified = true)
        assertEquals("screen_read_required", returned.uiRefusal(unattended = true, reading = false))
        assertNull(returned.uiRefusal(unattended = true, reading = true))
    }
}
