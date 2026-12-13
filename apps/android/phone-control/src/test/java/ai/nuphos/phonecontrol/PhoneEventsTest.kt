package ai.nuphos.phonecontrol

import android.os.BatteryManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneEventsTest {
    @Test fun batteryReadAndTriggersAgreeOnChargingAndUnknownStates() {
        assertEquals(true, chargingStatus(BatteryManager.BATTERY_STATUS_CHARGING))
        assertEquals(true, chargingStatus(BatteryManager.BATTERY_STATUS_FULL))
        assertEquals(false, chargingStatus(BatteryManager.BATTERY_STATUS_DISCHARGING))
        assertEquals(false, chargingStatus(BatteryManager.BATTERY_STATUS_NOT_CHARGING))
        assertNull(chargingStatus(BatteryManager.BATTERY_STATUS_UNKNOWN))
    }

    @Test fun notificationIdsStayStableForTheSamePostAndRespectSubscriptionChanges() {
        val events = PhoneEventFilter()
        events.packages = setOf("test.app")
        val id = events.notification("test.app", "key", 100)
        assertNotNull(id)
        assertNull(events.notification("other", "key", 100))
        assertEquals(id, events.notification("test.app", "key", 100))
        assertNotEquals(id, events.notification("test.app", "key", 101))
        events.packages = emptySet()
        assertNull(events.notification("test.app", "key", 100))
    }

    @Test fun initialAndRepeatedBatteryReportsNeverTriggerTasks() {
        val events = PhoneEventFilter()
        events.chargingStates = setOf(true, false)
        assertFalse(events.changed(true))
        assertFalse(events.changed(true))
        assertTrue(events.changed(false))
        assertFalse(events.changed(false))
        assertTrue(events.changed(true))
        events.chargingStates = emptySet()
        events.chargingStates = setOf(false)
        assertFalse(events.changed(false))
        assertFalse(events.changed(true))
        assertTrue(events.changed(false))
    }
}
