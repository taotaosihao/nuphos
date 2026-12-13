package ai.nuphos.phonecontrol

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class ReplyDecision { CANCELLED, STALE, SUBMITTED }

// A notification can be replaced with the same key while its confirmation is open.
internal suspend fun <T : Any> submitNotificationReply(
    original: T,
    confirm: suspend () -> Boolean,
    current: () -> T?,
    submit: (T) -> Unit,
): ReplyDecision {
    if (!confirm()) return ReplyDecision.CANCELLED
    currentCoroutineContext().ensureActive()
    val latest = current()
    if (latest == null || latest != original) return ReplyDecision.STALE
    submit(latest)
    return ReplyDecision.SUBMITTED
}
