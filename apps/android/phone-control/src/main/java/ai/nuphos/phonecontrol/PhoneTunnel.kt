package ai.nuphos.phonecontrol

import android.app.KeyguardManager
import android.app.Application
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONException
import org.json.JSONObject

/** Serialize network callbacks with user stop. A replaced socket cannot resume a stream. */
internal class PhoneTunnel(
    private val context: Application,
    private val request: Request,
    private val state: (Int) -> Unit,
    private val stop: (Int) -> Unit,
    private val display: PhoneDisplaySession,
) : WebSocketListener() {
    private val handler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .followRedirects(false).retryOnConnectionFailure(false).build()
    private var socket: WebSocket? = null
    private var stream: String? = null
    private var streamClosed: CompletableDeferred<Unit>? = null
    private var subscriptionRevision = 0
    private val scope = MainScope()
    private val tools = PhoneTools(display)
    private var events: PhoneEvents? = null
    private var preview: Job? = null
    private var previewId: String? = null
    private var action: String? = null
    private var automated = false
    private val calls = PhoneCalls()
    private var awaitingNetwork = false
    private var running: Job? = null
    private var lastState: String? = null
    private var retryDelay = 1000L

    fun networkAvailable() {
        if (!awaitingNetwork) return
        handler.removeCallbacksAndMessages(null)
        connect()
    }

    fun connect() {
        awaitingNetwork = false
        socket = client.newWebSocket(request, this)
    }

    fun cancelDisplayCall(reason: String) {
        preview?.cancel()
        previewId?.let { socket?.send(JSONObject().put("t", "close").put("s", it).toString()) }
        previewId = null
        socket?.let(::report)
        val id = stream ?: return
        val tool = action ?: return
        if (running?.isActive != true) return
        val error = if (tool in listOf("screen_read", "wait", "screenshot")) reason else "result_unknown"
        val result = JSONObject().put("error", error).put("reason", reason)
        closeStream()
        socket?.send(JSONObject().put("t", "data").put("s", id).put("d", result.toString()).toString())
    }

    private fun closeStream() {
        action = null
        running?.cancel()
        running = null
        stream = null
        streamClosed?.complete(Unit)
        streamClosed = null
    }

    fun disconnect() {
        awaitingNetwork = false
        handler.removeCallbacksAndMessages(null)
        events?.close()
        events = null
        preview?.cancel()
        previewId = null
        closeStream()
        val old = socket
        socket = null
        old?.cancel()
    }

    private fun current(ws: WebSocket, block: () -> Unit) {
        handler.post { if (socket === ws) block() }
    }

    private fun reconnect() {
        disconnect()
        awaitingNetwork = true
        state(R.string.reconnecting)
        handler.postDelayed(::connect, retryDelay)
        retryDelay = (retryDelay * 2).coerceAtMost(30000L)
    }

    private val timeout = Runnable { reconnect() }

    override fun onOpen(webSocket: WebSocket, response: Response) = current(webSocket) {
        lastState = null
        report(webSocket)
        handler.postDelayed(timeout, 20000L)
    }

    private fun report(ws: WebSocket): String {
        val service = PhoneAccessibilityService.connected
        val current = when {
            service == null -> "accessibility_off"
            service.getSystemService(KeyguardManager::class.java).isKeyguardLocked -> "locked"
            display.state is PhoneDisplayState.Manual || running?.isActive == true -> "busy"
            else -> "online"
        }
        val available = current != "locked" && service != null && display.previewAvailable
        val status = "$current:$available"
        if (lastState == status) return current
        lastState = status
        ws.send("""{"t":"status","status":{"localPhone":true,"virtualPreview":$available,"phoneState":"$current","agents":{}}}""")
        return current
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = current(webSocket) {
        if (response?.code in listOf(401, 403, 404)) stop(R.string.pair_again)
        else reconnect()
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = current(webSocket) {
        webSocket.close(1000, null)
        when (code) {
            4003 -> stop(R.string.pair_again)
            4000 -> stop(R.string.offline)
            else -> reconnect()
        }
    }

    override fun onMessage(webSocket: WebSocket, text: String) = current(webSocket) {
        try {
            receive(webSocket, JSONObject(text))
        } catch (_: JSONException) {
            stop(R.string.offline)
        }
    }

    private fun receive(ws: WebSocket, frame: JSONObject) {
        val id = frame.optString("s")
        fun reply(type: String) = JSONObject().put("t", type).put("s", id)
        when (frame.getString("t")) {
            "phone_rules" -> {
                subscriptionRevision++
                val subscriptions = events ?: PhoneEvents(context) { event ->
                    // A notification posted by a click can otherwise start a Task before that
                    // click has returned its screen. Send only while the same rules are live.
                    val revision = subscriptionRevision
                    val pending = streamClosed
                    scope.launch {
                        pending?.await()
                        if (socket === ws && revision == subscriptionRevision) {
                            ws.send(JSONObject().put("t", "phone_event").put("event", event).toString())
                        }
                    }
                }.also { events = it }
                subscriptions.update(frame.getJSONObject("rules"))
            }
            "ping" -> {
                events?.refreshPermissions()
                handler.removeCallbacks(timeout)
                handler.postDelayed(timeout, frame.getLong("every").coerceIn(1000L, 60000L) * 3)
                retryDelay = 1000L
                val availability = report(ws)
                ws.send("""{"t":"pong"}""")
                state(when (availability) {
                    "locked" -> R.string.unlock_required
                    "accessibility_off" -> R.string.accessibility_required
                    else -> R.string.online
                })
            }
            "open" -> {
                val purpose = frame.optString("purpose")
                if (purpose == "phonePreview" && id.isNotBlank() && previewId == null && display.previewAvailable) {
                    previewId = id
                    ws.send(reply("opened").toString())
                    preview = scope.launch {
                        val result = tools.call(JSONObject().put("tool", "virtual_preview"))
                        if (socket === ws && previewId == id) {
                            ws.send(reply("data").put("d", result.toString()).toString())
                            previewId = null
                        }
                    }
                    return
                }
                if (purpose !in listOf("phone", "phoneAutomation") || id.isBlank() || stream != null) {
                    ws.send(reply("close").put("reason", "Unsupported or busy").toString())
                    return
                }
                automated = purpose == "phoneAutomation"
                stream = id
                streamClosed = CompletableDeferred()
                ws.send(reply("opened").toString())
            }
            "close" -> if (stream == id) closeStream() else if (previewId == id) {
                preview?.cancel()
                previewId = null
            }
            "data" -> if (stream == id) {
                val data = JSONObject(frame.getString("d"))
                // Older backends open one stream per call but omit callId.
                if (!calls.accept(data.optString("callId", id))) {
                    ws.send(reply("data").put("d", """{"error":"result_unknown","reason":"duplicate_call"}""").toString())
                    return
                }
                if (running?.isActive == true) {
                    ws.send(reply("data").put("d", """{"error":"busy"}""").toString())
                    return
                }
                data.put("unattended", automated)
                action = data.optString("tool")
                running = scope.launch {
                    val result = tools.call(data)
                    if (socket === ws && stream == id) {
                        ws.send(reply("data").put("d", result.toString()).toString())
                    }
                }
            }
        }
    }
}
