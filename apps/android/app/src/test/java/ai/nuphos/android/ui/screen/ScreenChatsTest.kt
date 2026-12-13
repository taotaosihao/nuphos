package ai.nuphos.android.ui.screen

import ai.nuphos.android.data.JsonValue
import ai.nuphos.android.model.AgentConversation
import ai.nuphos.android.model.InputRequest
import ai.nuphos.phonecontrol.ScreenTaskPhase
import ai.nuphos.phonecontrol.ScreenTaskStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ScreenChatsTest {
    @Test fun defaultBotIsScopedByAccountAndWorkspace() {
        val key = screenBotKey("one", "team")
        assertEquals(key, screenBotKey("one", "team"))
        assertNotEquals(key, screenBotKey("two", "team"))
        assertNotEquals(key, screenBotKey("one", "other"))
        assertNotEquals(key, screenBotKey("onet", "eam"))
    }

    @Test fun onlyAvailableWorkspaceBotsAreOffered() {
        val bot = AgentConversation("a", teamId = "team", avatar = "05-rembrandt")
        val rows = listOf(bot, bot.copy(sessionId = "b", teamId = "other"),
            bot.copy(sessionId = "c", archivedAt = java.time.Instant.EPOCH),
            bot.copy(sessionId = "d", avatar = null), bot.copy(sessionId = "e", kind = "channel"))
        assertEquals(listOf(bot), screenBots(rows, "team"))
    }

    @Test fun approvalTakesPrecedenceOverRunningAndTargetsItsOwnTask() {
        val running = ScreenTaskStatus("team", "run", ScreenTaskPhase.Running)
        val reply = ScreenTaskStatus("team", "input", ScreenTaskPhase.Waiting)
        val approval = ScreenTaskStatus("team", "review", ScreenTaskPhase.Approval)
        assertEquals(approval, chooseScreenTask(running, listOf(reply, approval)))
        assertEquals(running, chooseScreenTask(running, listOf(running.copy(sessionId = "other"))))
        assertNull(chooseScreenTask(null, emptyList()))
    }

    @Test fun modelRequestsAndRuntimeApprovalRemainDistinctFromOrdinaryWork() {
        val row = AgentConversation("task", runtimeState = JsonValue.parse("""{"state":"active"}"""))
        val active = row.copy(runtimeState = JsonValue.parse("""{
            "state": "active",
            "requests": [{"kind": "client-tool"}, {"kind": "agent-permission"}]
        }"""))
        assertEquals(ScreenTaskPhase.Approval, active.screenPhase())
        assertEquals(ScreenTaskPhase.Approval, row.copy(inputRequests = listOf(InputRequest("plan", planId = "p"))).screenPhase())
        assertEquals(ScreenTaskPhase.Waiting, row.copy(inputRequests = listOf(InputRequest("question"))).screenPhase())
        assertEquals(ScreenTaskPhase.Running, row.screenPhase())
        assertNull(row.copy(runtimeState = JsonValue.parse("""{"state":"active","phase":"resume_disconnected"}""")).screenPhase())
    }

    @Test fun contextHeadingAppearsOnlyWithIncludedScreenContent() {
        val heading = "[Screen context from example]"
        assertEquals("question", screenQuestion(" question ", heading, "", false))
        assertEquals("question\n\n$heading\nscreen text", screenQuestion("question", heading, "screen text", true))
        assertEquals(heading, screenQuestion("", heading, "", true))
    }

    @Test fun aCompactPreviewStillSubmitsTheFullSelectedText() {
        val content = "first\nsecond\n" + "a".repeat(7970) + "last"
        assertEquals("ask\n\n[app]\n$content", screenQuestion("ask", "[app]", content, false))
        assertEquals("ask", screenQuestion("ask", "[app]", "", false))
    }
}
