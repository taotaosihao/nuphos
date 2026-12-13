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

    @Test fun batteryRulesFireOnlyWhenAThresholdIsCrossedInItsDirection() {
        val events = PhoneEventFilter()
        val low = BatteryThreshold(20, "below")
        val high = BatteryThreshold(80, "above")
        events.batteryThresholds = setOf(low, high)
        assertEquals(emptyList<BatteryThreshold>(), events.batteryCrossings(20))
        assertEquals(listOf(high), events.batteryCrossings(80))
        assertEquals(emptyList<BatteryThreshold>(), events.batteryCrossings(80))
        assertEquals(listOf(low), events.batteryCrossings(19))
        assertEquals(emptyList<BatteryThreshold>(), events.batteryCrossings(20))
        events.batteryThresholds = emptySet()
        events.batteryThresholds = setOf(high)
        assertEquals(emptyList<BatteryThreshold>(), events.batteryCrossings(99))
    }

    @Test fun connectionEventsOnlyIncludeNamesSelectedByAnEnabledRule() {
        val any = PhoneConnectionSelector(true, null)
        val named = PhoneConnectionSelector(true, "Home")
        val rules = setOf(any, named, PhoneConnectionSelector(false, "Home"))
        assertEquals(named, rules.observedConnection(true, "Home"))
        assertEquals(any, rules.observedConnection(true, "Other network"))
        assertNull(rules.observedConnection(false, "Other network"))
        assertNull(rules.observedConnection(false, null))
    }

    @Test fun appRulesRequireTheForegroundPackageToChange() {
        val events = PhoneEventFilter()
        events.appPackages = setOf("test.app")
        events.setForegroundApp("test.app")
        assertFalse(events.appOpened("test.app"))
        assertFalse(events.appOpened("other.app"))
        assertTrue(events.appOpened("test.app"))
        assertFalse(events.appOpened("test.app"))
    }

    @Test fun geofenceIgnoresFixesThatOverlapItsBoundary() {
        assertEquals(true, insideGeofence(75f, 20f, 100f))
        assertNull(insideGeofence(95f, 20f, 100f))
        assertNull(insideGeofence(105f, 20f, 100f))
        assertEquals(false, insideGeofence(125f, 20f, 100f))
    }
}
