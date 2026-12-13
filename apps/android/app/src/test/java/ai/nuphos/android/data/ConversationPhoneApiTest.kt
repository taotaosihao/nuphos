package ai.nuphos.android.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationPhoneApiTest {
    @Test fun offlineSelectionDoesNotMoveToAnOnlinePhone() = runBlocking {
        val api = ConversationPhoneApi("token", "team", "task/a") { method, path, bearer, query, body, encoded ->
            assertEquals("GET", method)
            assertEquals("agent/conversations/task%2Fa/phone", path)
            assertEquals("token", bearer)
            assertEquals(listOf("teamId" to "team"), query)
            assertNull(body)
            assertTrue(encoded)
            """{"phones":[{"deviceId":"a","label":"Phone","enabled":false,"state":"online"},
                {"deviceId":"b","label":"Phone","enabled":true,"state":"offline"}],"phone":null}"""
        }
        val result = api.read()
        assertEquals("b", result.selected?.deviceId)
        assertEquals(listOf("Phone · a", "Phone · b"), result.phones.map(result::label))
    }

    @Test fun selectAndStopUseTheExactIdAndExplicitNull() = runBlocking {
        val changes = mutableListOf<JsonValue?>()
        val api = ConversationPhoneApi("token", "team", "task") { method, _, _, _, body, _ ->
            assertEquals("PATCH", method)
            changes.add(body?.get("deviceId"))
            """{"phones":[]}"""
        }
        api.select("phone-b")
        assertNull(api.select(null).selected)
        assertEquals(listOf(JsonValue.Str("phone-b"), JsonValue.Null), changes)
    }
}
