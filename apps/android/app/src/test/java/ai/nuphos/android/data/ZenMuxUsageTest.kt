package ai.nuphos.android.data

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class ZenMuxUsageTest {
    @Test fun managerKeyIsOnlySentInTheAuthorizationHeader() {
        val request = ZenMuxManagement.request("fixture-manager-key")
        assertEquals("GET", request.method)
        assertEquals("https://zenmux.dev/api/v1/management/subscription/detail", request.url.toString())
        assertEquals("Bearer fixture-manager-key", request.header("Authorization"))
        assertFalse(request.toString().contains("fixture-manager-key"))
    }

    @Test fun rejectsEmptyAndMultilineKeysBeforeSending() {
        for (key in listOf("", " ", "key\nline", "abc\r", "a".repeat(4097))) {
            assertThrows(ManagerKeyRejected::class.java) { ZenMuxManagement.request(key) }
        }
    }

    @Test fun subscriptionWindowsKeepFractionsResetTimesAndFlowValues() {
        val usage = ZenMuxManagement.decode(200, """
            {"data":{"plan":{"tier":"max"},
             "quota_5_hour":{"usage_percentage":0.0715,"used_flows":57.2,"max_flows":800,
              "remaining_flows":742.8,"resets_at":"2026-03-24T08:35:09.000Z","remaining_resets":1},
             "quota_7_day":{"usage_percentage":0,"used_flows":0,"max_flows":6000,
              "remaining_flows":6000,"resets_at":null},
             "quota_monthly":{"max_flows":34000}}}
        """.trimIndent())
        assertEquals(0.0715, usage.hours.fraction, 0.000001)
        assertEquals(742.8, usage.hours.remaining, 0.01)
        assertEquals("2026-03-24T08:35:09.000Z", usage.hours.resetsAt)
        assertNull(usage.week.resetsAt)
        assertEquals(6000.0, usage.week.limit, 0.01)
    }

    @Test fun rejectedCredentialsAndTemporaryErrorsNeverEchoResponseBodies() {
        for (status in listOf(401, 403, 422, 429, 500)) {
            val error = assertThrows(IOException::class.java) { ZenMuxManagement.decode(status, "private") }
            assertEquals(status == 401 || status == 403, error is ManagerKeyRejected)
            assertEquals(status == 422 || status == 429, error is UsageRateLimited)
            assertFalse(error.toString().contains("private"))
        }
        assertThrows(IllegalArgumentException::class.java) { ZenMuxManagement.decode(200, """{"data":{}}""") }
    }
}
