package ai.nuphos.android.data

import ai.nuphos.phonecontrol.PhoneControlHost
import android.content.Context
import kotlinx.serialization.Serializable
import java.net.URLEncoder

@Serializable
internal data class ConversationPhone(
    val deviceId: String,
    val label: String,
    val state: String,
    val enabled: Boolean,
)

@Serializable
internal data class ConversationPhones(val phones: List<ConversationPhone>) {
    val selected get() = phones.singleOrNull { it.enabled }

    fun label(phone: ConversationPhone): String =
        if (phones.count { it.label == phone.label } > 1) "${phone.label} · ${phone.deviceId.takeLast(8)}"
        else phone.label
}

internal class ConversationPhoneApi(
    private val token: String,
    teamId: String,
    sessionId: String,
    private val send: suspend (String, String, String, List<Pair<String, String>>, JsonValue?, Boolean) -> String =
        { method, path, bearer, query, body, encoded ->
            AgentChatApi.send(method, path, bearer, query, body, encodedPath = encoded)
        },
) {
    private val path = "agent/conversations/${URLEncoder.encode(sessionId, "UTF-8").replace("+", "%20")}/phone"
    private val query = listOf("teamId" to teamId)

    suspend fun read() = request("GET", null)

    suspend fun select(deviceId: String?) = request(
        "PATCH",
        JsonValue.obj("deviceId" to (deviceId?.let { JsonValue.Str(it) } ?: JsonValue.Null)),
    )

    private suspend fun request(method: String, body: JsonValue?): ConversationPhones =
        Http.json.decodeFromString<ConversationPhones>(send(method, path, token, query, body, true))
}

internal suspend fun creationPhones(token: String, teamId: String): ConversationPhones =
    Http.json.decodeFromString<ConversationPhones>(
        AgentChatApi.send("GET", "agent/phones", token, listOf("teamId" to teamId)),
    )

internal fun runningPhoneId(context: Context, token: String): String? {
    if (!PhoneControlHost.isRunning()) return null
    if (PhoneControlHost.pairedServer(context) != NuphosApi.baseUrl(token).trimEnd('/')) return null
    return PhoneControlHost.pairedDeviceId(context)
}
