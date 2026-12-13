package ai.nuphos.phonecontrol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationReplyTest {
    @Test fun rejectionCannotSubmit() = runBlocking {
        val result = submitNotificationReply("A", { false }, { error("No lookup") }) { error("No submit") }
        assertEquals(ReplyDecision.CANCELLED, result)
    }

    @Test fun replacedOrRemovedRecipientCannotSubmit() = runBlocking {
        for (recipient in listOf("B", null)) {
            val result = submitNotificationReply("A", { true }, { recipient }) { error("No submit") }
            assertEquals(ReplyDecision.STALE, result)
        }
    }

    @Test fun confirmedUnchangedRecipientGetsOneSubmission() = runBlocking {
        val sent = mutableListOf<String>()
        val result = submitNotificationReply("A", { true }, { "A" }) { sent.add(it) }
        assertEquals(ReplyDecision.SUBMITTED, result)
        assertEquals(listOf("A"), sent)
    }
}
