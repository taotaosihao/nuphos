package ai.nuphos.android.ui.screen

import ai.nuphos.android.NuphosApplication
import ai.nuphos.android.data.NuphosApi
import ai.nuphos.android.model.AgentConversation
import ai.nuphos.android.model.ChatMessage
import ai.nuphos.android.model.ChatPart
import ai.nuphos.android.model.ComposerSubmission
import ai.nuphos.android.session.AgentStore
import ai.nuphos.android.session.AiAccess
import ai.nuphos.android.session.ChannelSession
import ai.nuphos.android.session.ChatSession
import ai.nuphos.android.session.HomeCreation
import ai.nuphos.android.session.RuntimeObservation
import ai.nuphos.android.session.RuntimeSelections
import ai.nuphos.android.ui.chats.ChannelWake
import ai.nuphos.phonecontrol.ScreenCapture
import ai.nuphos.phonecontrol.ScreenTaskPhase
import ai.nuphos.phonecontrol.ScreenTaskStatus
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

internal data class ScreenTarget(
    val label: String,
    val teamId: String,
    val botId: String? = null,
    val runtimeId: String? = null,
    val taskId: String? = null,
)

/** Screen payloads and the last quick conversation stay in memory for the current account and workspace. */
internal class ScreenChats(private val app: NuphosApplication) {
    data class Workspace(val store: AgentStore, val account: String, val team: String, val generation: Long, val revision: Long, val consent: Long)
    data class Request(val id: Long, val workspace: Workspace, val capture: ScreenCapture?, val voice: Boolean)
    data class Message(val id: String, val text: String, val reply: Boolean)

    sealed class Thread(val workspace: Workspace) {
        abstract val id: String
        abstract val title: String
        abstract val writable: Boolean
        abstract val error: String?
        abstract fun messages(): List<Message>

        class Task(workspace: Workspace, val session: ChatSession) : Thread(workspace) {
            override val id get() = session.sessionId
            override val title get() = session.title
            override val writable get() = session.canSubmit && !session.isArchived
            override val error get() = session.uploadError ?: session.loadError ?: session.error
            override fun messages() = session.messages.takeLast(30).mapNotNull { message ->
                val text = message.text
                if (message.role == ChatMessage.Role.System || text.isBlank()) null
                else Message(message.id, text, message.role == ChatMessage.Role.Assistant)
            }
        }

        class Bot(workspace: Workspace, val target: ScreenTarget, val session: ChannelSession) : Thread(workspace) {
            override val id get() = session.channelId
            override val title get() = session.title
            override val writable get() = session.loaded && !session.fromDevice && session.loadError == null &&
                !session.readOnly && session.waitingPostId == null
            override val error get() = session.sendError ?: session.loadError
            override fun messages() = session.posts.takeLast(30).mapNotNull { post ->
                post.text.takeIf { it.isNotBlank() && !post.isRecord }?.let { Message(post.id, it, post.isAgent) }
            }
        }
    }

    private val auth get() = app.authSession
    val visible = MutableStateFlow(false)
    private var serial = 0L
    private var request: Request? = null
    private var recent by mutableStateOf<Thread?>(null)
    private var outcome by mutableStateOf<ScreenTaskPhase?>(null)
    private var outcomeWatch: Job? = null

    fun workspace(): Workspace? {
        val store = app.screenStore ?: return null
        val account = auth.user?.id ?: return null
        val team = store.selectedTeam?.id ?: return null
        if (!auth.aiAllowed || auth.token.isNullOrBlank()) return null
        return Workspace(store, account, team, auth.generation, store.workspaceRevision, AiAccess.revision)
    }

    fun current(workspace: Workspace) = this.workspace() == workspace

    fun stage(capture: ScreenCapture?, voice: Boolean): Request? = workspace()?.let {
        Request(++serial, it, capture, voice).also { request = it }
    }

    fun request(id: Long): Request? = request?.takeIf { it.id == id && current(it.workspace) }

    fun dismiss(id: Long) { if (request?.id == id) request = null }

    fun clear() {
        request = null
        recent = null
        outcomeWatch?.cancel()
        outcomeWatch = null
        outcome = null
    }

    fun recent(workspace: Workspace): Thread? = recent?.takeIf { it.workspace == workspace && current(workspace) }

    fun existing(workspace: Workspace, target: ScreenTarget): Thread? {
        if (!current(workspace) || target.teamId != workspace.team) return null
        val store = workspace.store
        target.taskId?.let { id ->
            val row = store.conversations.firstOrNull { it.sessionId == id && !it.isArchived && !it.isChannel &&
                !it.isBot && it.readOnly != true && (it.teamId == null || it.teamId == workspace.team) } ?: return null
            return Thread.Task(workspace, store.session(row).also { it.seedFromListRow(row) })
        }
        val chat = store.channels.firstOrNull { target.botId != null && it.botId == target.botId && !it.isArchived }
            ?: return null
        return store.channelSession(chat.sessionId, chat.displayTitle)?.let { Thread.Bot(workspace, target, it) }
    }

    suspend fun destination(workspace: Workspace, target: ScreenTarget?): Thread? {
        if (!current(workspace) || (target != null && target.teamId != workspace.team)) return null
        if (target != null) existing(workspace, target)?.let { return it }
        val store = workspace.store
        if (target?.taskId != null) return null
        if (target?.botId != null) {
            if (store.bots.none { it.sessionId == target.botId && !it.isArchived && it.isBot }) return null
            val chat = store.openBotChat(target.botId) ?: return null
            if (!current(workspace)) return null
            return store.channelSession(chat, target.label)?.let { Thread.Bot(workspace, target, it) }
        }
        val selection = if (target?.runtimeId != null) {
            if (app.screenTargets().none { it.runtimeId == target.runtimeId && it.teamId == workspace.team }) return null
            RuntimeSelections.Selection(workspace.account, workspace.team).apply { saveCatalog(store.creationRuntimes.orEmpty()) }
                .takeIf { it.select(target.runtimeId) } ?: return null
        } else {
            auth.runtimeSelections.bind(workspace.account, workspace.team).takeIf {
                if (it.reselectionRequired) return null
                it.selected != null
            }
        }
        if (!current(workspace)) return null
        if (selection == null && ai.nuphos.android.phone.PhoneRuntime.controller != null && !HomeCreation.canStart(store.creationRuntimes)) return null
        if (!store.credentialsReady) store.loadCredentialOptions()
        if (!current(workspace)) return null
        return store.newSession(selection)?.let { Thread.Task(workspace, it) }
    }

    suspend fun load(thread: Thread) {
        when (thread) {
            is Thread.Task -> if (thread.session.needsLoad || thread.session.loadError != null) thread.session.load()
            is Thread.Bot -> if (thread.session.needsLoad || thread.session.loadError != null) thread.session.refresh(force = true)
        }
    }

    suspend fun follow(thread: Thread) {
        if (!current(thread.workspace)) return
        when (thread) {
            is Thread.Task -> thread.session.pollWhileIdle()
            is Thread.Bot -> coroutineScope {
                launch { thread.session.poll() }
                val botId = thread.target.botId ?: return@coroutineScope
                thread.workspace.store.refreshRuntimeDevices()
                while (current(thread.workspace)) {
                    thread.workspace.store.loadAgentTurns(listOf(botId))
                    delay(3_000)
                }
            }
        }
    }

    fun send(thread: Thread, submission: ComposerSubmission): Boolean {
        val workspace = thread.workspace
        if (!current(workspace) || !thread.writable || currentPhase(thread) == ScreenTaskPhase.Approval) return false
        val previous = thread.messages().filter { it.reply }.map { it.id }.toSet()
        val accepted = when (thread) {
            is Thread.Task -> thread.session.send(submission)
            is Thread.Bot -> {
                val user = auth.user ?: return false
                val bot = thread.session.agents.firstOrNull { it.sessionId == thread.target.botId }
                val runtimeId = workspace.store.bots.firstOrNull { it.sessionId == thread.target.botId }?.runtimeId
                val paused = ChannelWake.pausedBox(bot?.presence?.state, bot?.ownerId == user.id, runtimeId,
                    workspace.store.creationRuntimes, workspace.store.agentDevices)
                thread.session.send(submission, user.id, user.name, user.avatar, app.incomingShareScope,
                    allowed = { current(workspace) && !thread.session.readOnly },
                    waking = runtimeId?.takeIf { paused != null }?.let { ChannelSession.BoxWake(it) })
            }
        }
        if (accepted) {
            recent = thread
            outcome = null
            outcomeWatch?.cancel()
            outcomeWatch = app.incomingShareScope.launch {
                val ended = snapshotFlow {
                    if (!current(workspace)) return@snapshotFlow ScreenTaskPhase.Stopped
                    val phase = currentPhase(thread)
                    when {
                        phase == ScreenTaskPhase.Failed || phase == ScreenTaskPhase.Stopped -> phase
                        phase == null && thread.messages().any { it.reply && it.id !in previous } -> ScreenTaskPhase.Done
                        else -> null
                    }
                }.first { it != null }
                if (!current(workspace)) return@launch
                outcome = ended
                delay(7_000)
                outcome = null
            }
        }
        return accepted
    }

    fun working(thread: Thread): Boolean = when (thread) {
        is Thread.Task -> !thread.session.idle || thread.session.runtimeTurnActive || thread.session.uploadBusy
        is Thread.Bot -> thread.session.posts.any { it.sending } ||
            thread.target.botId?.let { thread.workspace.store.typingIn(it, thread.id) } == true
    }

    fun currentPhase(thread: Thread): ScreenTaskPhase? = when (thread) {
        is Thread.Task -> {
            val runtime = thread.session.runtimeObservation?.takeIf { it.fresh(RuntimeObservation.now()) }?.snapshot
            val latest = thread.session.messages.lastOrNull { it.role == ChatMessage.Role.Assistant }
            when {
                needsApproval(runtime) || latest?.parts?.any {
                    it is ChatPart.Tool && it.state == ChatPart.Tool.State.ApprovalRequested
                } == true -> ScreenTaskPhase.Approval
                thread.session.stoppedByUser -> ScreenTaskPhase.Stopped
                working(thread) -> ScreenTaskPhase.Running
                thread.error != null -> ScreenTaskPhase.Failed
                else -> null
            }
        }
        is Thread.Bot -> when {
            thread.session.questions.isNotEmpty() -> ScreenTaskPhase.Waiting
            thread.session.wakeFailed || thread.error != null -> ScreenTaskPhase.Failed
            working(thread) -> ScreenTaskPhase.Running
            else -> null
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun statuses() = snapshotFlow { workspace() }.flatMapLatest { workspace ->
        val token = auth.token
        if (workspace == null || token == null) flowOf<ScreenTaskStatus?>(null) else combine(
            snapshotFlow {
                recent(workspace)?.let { thread ->
                    // A closed panel stops polling its thread. Use its in-flight sends and stream
                    // here, and the workspace read below for remote or paused work.
                    val inFlight = when (thread) {
                        is Thread.Task -> !thread.session.idle || thread.session.uploadBusy
                        is Thread.Bot -> thread.session.posts.any { it.sending } && thread.session.wakeFailed.not()
                    }
                    val phase = if (inFlight) {
                        currentPhase(thread).takeIf { it == ScreenTaskPhase.Approval } ?: ScreenTaskPhase.Running
                    } else outcome
                    phase?.let { ScreenTaskStatus(workspace.team, thread.id, it) }
                }
            },
            flow<List<AgentConversation>> {
                emit(emptyList())
                while (current(workspace)) {
                    val rows = try {
                        NuphosApi.conversations(token, workspace.team, limit = 30).rows
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                    if (current(workspace)) emit(rows)
                    delay(5_000)
                }
            },
        ) { local, rows ->
            if (!current(workspace)) null else {
                val thread = recent(workspace)
                val remote = rows.filter { !it.isArchived && !it.isChannel && it.readOnly != true &&
                    (it.teamId == null || it.teamId == workspace.team) }.mapNotNull { row ->
                    row.screenPhase()?.let { phase ->
                        // Approvals always open the agent's Task where the decision card lives.
                        val id = if (phase == ScreenTaskPhase.Running && thread is Thread.Bot && row.sessionId == thread.target.botId)
                            thread.id else row.sessionId
                        ScreenTaskStatus(workspace.team, id, phase)
                    }
                }
                chooseScreenTask(local, remote)
            }
        }
    }
}

internal fun needsApproval(runtime: ai.nuphos.android.data.JsonValue?): Boolean =
    runtime?.get("requests")?.arrayValue?.any {
        it["kind"]?.stringValue in setOf("permission-grant", "agent-permission", "authorization-rule")
    } == true

internal fun AgentConversation.screenPhase(): ScreenTaskPhase? {
    val waiting = waitingOn
    return when {
        needsApproval(runtimeState) || waiting?.planId != null || waiting?.category == "tool_authorization" -> ScreenTaskPhase.Approval
        waiting != null -> ScreenTaskPhase.Waiting
        runtimeState?.get("phase")?.stringValue == "resume_disconnected" -> null
        runtimeState?.get("state")?.stringValue == "active" || activeRun?.get("streamId")?.stringValue?.isNotBlank() == true ->
            ScreenTaskPhase.Running
        else -> null
    }
}

internal fun chooseScreenTask(local: ScreenTaskStatus?, remote: List<ScreenTaskStatus>): ScreenTaskStatus? =
    (listOfNotNull(local) + remote).minByOrNull { it.phase.ordinal }

internal fun screenQuestion(question: String, heading: String?, text: String, hasImage: Boolean): String = buildString {
    append(question.trim())
    if (heading != null && (text.isNotBlank() || hasImage)) {
        if (isNotEmpty()) append("\n\n")
        append(heading)
        if (text.isNotBlank()) append('\n').append(text)
    }
}
