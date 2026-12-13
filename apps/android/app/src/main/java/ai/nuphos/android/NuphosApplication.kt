package ai.nuphos.android

import android.app.Application
import android.content.Intent
import ai.nuphos.android.model.ComposerAttachment
import ai.nuphos.android.phone.PhoneRuntime
import ai.nuphos.android.session.AgentStore
import ai.nuphos.android.session.screenPhoneRuntimes
import ai.nuphos.android.session.ConversationLink
import ai.nuphos.android.ui.screen.ScreenChatActivity
import ai.nuphos.android.ui.screen.ScreenChats
import ai.nuphos.android.ui.screen.ScreenTarget
import ai.nuphos.android.ui.screen.screenBotTarget
import ai.nuphos.android.ui.screen.screenBots
import ai.nuphos.phonecontrol.ScreenCapture
import ai.nuphos.phonecontrol.ScreenChatHost
import ai.nuphos.phonecontrol.R as PhoneControlR
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ai.nuphos.android.data.TokenStore
import ai.nuphos.android.session.AuthSession
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class NuphosApplication : Application(), ScreenChatHost {
    internal var screenStore: AgentStore? by mutableStateOf(null)
    internal val screenChats by lazy { ScreenChats(this) }
    override val screenChatVisible get() = screenChats.visible
    override fun screenTaskStatuses() = screenChats.statuses()

    override fun openScreenChat(capture: ScreenCapture?, voice: Boolean) {
        val request = screenChats.stage(capture, voice)
        if (request == null) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        try {
            startActivity(Intent(this, ScreenChatActivity::class.java)
                .putExtra(ScreenChatActivity.REQUEST, request.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: RuntimeException) {
            screenChats.dismiss(request.id)
            android.widget.Toast.makeText(this, PhoneControlR.string.ball_open_failed, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    override fun openScreenConversation(teamId: String, sessionId: String) {
        if (screenChats.workspace()?.team != teamId) return
        conversationLinks.offer(ConversationLink(teamId, sessionId))
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    internal suspend fun screenTargets(): List<ScreenTarget> {
        val store = screenStore ?: return emptyList()
        val team = store.selectedTeam?.id ?: return emptyList()
        val device = if (PhoneRuntime.controller?.state?.value != ai.nuphos.android.phone.PhoneRuntimeState.Ready) null
        else withContext(Dispatchers.IO) {
            try { PhoneRuntime.deviceId(this@NuphosApplication) } catch (_: java.io.IOException) { null }
        }
        if (!authSession.aiAllowed || screenStore !== store || store.selectedTeam?.id != team) return emptyList()
        return buildList {
            for (runtime in screenPhoneRuntimes(store.creationRuntimes.orEmpty(), device)) {
                val label = if (runtime.provider == "dsh") "DeepSeek Harness" else "Codex"
                add(ScreenTarget(getString(PhoneControlR.string.ball_local, label), team, runtimeId = runtime.id))
            }
            for (bot in screenBots(store.bots, team)) add(screenBotTarget(bot, team))
            for (task in store.listedConversations.filter { it.readOnly != true && !it.isArchived && !it.isProject && !it.isChannel }
                .take(20)) {
                add(ScreenTarget(getString(PhoneControlR.string.ball_task_target, task.displayTitle), team, taskId = task.sessionId))
            }
        }
    }

    internal fun openScreenDraft(text: String, jpeg: ByteArray?, target: ScreenTarget?) {
        val workspace = screenChats.workspace() ?: return
        if (target != null && target.teamId != workspace.team) return
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        incomingShareScope.launch {
            if (target != null && target !in screenTargets()) {
                android.widget.Toast.makeText(this@NuphosApplication, R.string.agent_select_runtime_before_start, android.widget.Toast.LENGTH_LONG).show()
                return@launch
            }
            if (!screenChats.current(workspace)) return@launch
            val id = try {
                incomingShares.begin(workspace.account)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (id == null) {
                android.widget.Toast.makeText(this@NuphosApplication, R.string.shell_share_busy, android.widget.Toast.LENGTH_LONG).show()
                return@launch
            }
            try {
                val files = if (jpeg == null) emptyList() else withContext(Dispatchers.IO) {
                    incomingShares.prepare(listOf(ComposerAttachment(name = "screen.jpg", kind = ComposerAttachment.Kind.Image(jpeg))))
                }
                val store = screenStore
                val runtimeId = target?.runtimeId
                val ready = screenChats.current(workspace) &&
                    (runtimeId == null || authSession.runtimeSelections.bind(workspace.account, workspace.team).run {
                    saveCatalog(store?.creationRuntimes.orEmpty())
                    select(runtimeId)
                })
                if (!ready) {
                    files.forEach { it.releaseOwnedCopy() }
                    incomingShares.cancel(id)
                } else {
                    incomingShares.suggestBot(id, target?.botId)
                    incomingShares.loaded(id, text, files)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                incomingShares.failed(id, getString(R.string.shell_share_read_failed))
            }
        }
    }

    lateinit var incomingShares: ai.nuphos.android.session.IncomingShares
        private set
    lateinit var shareDraftStore: ai.nuphos.android.data.ShareDraftStore
        private set
    val incomingShareScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)

    val conversationLinks = ai.nuphos.android.session.PendingConversationLink()
    lateinit var localNotifications: ai.nuphos.android.notifications.LocalNotifications
        private set
    lateinit var tokenStore: TokenStore
        private set
    lateinit var authSession: AuthSession
        private set

    lateinit var pushNotifications: ai.nuphos.android.notifications.PushNotifications
        private set

    private val appearancePreferences by lazy { getSharedPreferences("nuphos.appearance", MODE_PRIVATE) }
    var botAvatarsEnabled by mutableStateOf(true)
        private set

    fun updateBotAvatars(enabled: Boolean) {
        botAvatarsEnabled = enabled
        appearancePreferences.edit().putBoolean("botAvatars", enabled).apply()
        ai.nuphos.android.widget.BotWidgets.changed(this)
    }

    private val privacyPreferences by lazy { getSharedPreferences("nuphos.privacy", MODE_PRIVATE) }

    /** Account › Privacy › Send usage data, as iOS: on unless turned off, kept on this device only. */
    var sendUsageData by mutableStateOf(true)
        private set

    fun updateSendUsageData(enabled: Boolean) {
        sendUsageData = enabled
        privacyPreferences.edit().putBoolean("sendUsageData", enabled).apply()
    }

    override fun onCreate() {
        super.onCreate()
        // Debug builds log main-thread disk and network work and leaked closeables; nothing is penalised beyond logcat.
        if (BuildConfig.DEBUG) ai.nuphos.android.debug.StrictModePolicy.install()
        sendUsageData = privacyPreferences.getBoolean("sendUsageData", true)
        botAvatarsEnabled = appearancePreferences.getBoolean("botAvatars", true)
        ai.nuphos.android.model.Words.context = this
        getSharedPreferences("nuphos.backend", MODE_PRIVATE).getString("origin", null)?.let {
            runCatching { ai.nuphos.android.data.BackendOrigin.select(it) }
        }
        // Text drafts live in memory only, like iOS; delete the file earlier versions saved them in.
        deleteSharedPreferences(ai.nuphos.android.session.ComposerDrafts.LEGACY_PREFERENCES)
        shareDraftStore = ai.nuphos.android.data.ShareDraftStore(java.io.File(noBackupFilesDir, "share-drafts-v1"))
        incomingShares = ai.nuphos.android.session.IncomingShares(shareDraftStore,
            beforeLoad = { java.io.File(filesDir, "incoming-share-attachments").deleteRecursively() },
            onLegacyErased = { keys -> if (::authSession.isInitialized) authSession.composerDrafts.eraseMemory(keys) })
        tokenStore = TokenStore(this)
        authSession = AuthSession(this, tokenStore)
        localNotifications = ai.nuphos.android.notifications.LocalNotifications(this, { authSession.user?.id }, { authSession.aiAllowed })
        pushNotifications = ai.nuphos.android.notifications.PushNotifications(this)
        ai.nuphos.android.session.AiAccess.onRevoked = {
            incomingShareScope.launch { screenChats.clear() }
            pushNotifications.reset(clearPending = false)
            incomingShares.identityReset()
        }
        authSession.onIdentityReset = {
            // The phone's own runtime never keeps serving the previous account (#6328).
            ai.nuphos.android.phone.PhoneRuntime.identityReset()
            ai.nuphos.phonecontrol.PhoneControlHost.setScreenBall(this, false)
            screenChats.clear()
            pushNotifications.reset()
            // An unfinished Archive Bot is the account's own business.
            ai.nuphos.android.session.BotArchiveIssues.clearAll()
            incomingShares.identityReset()
            // The share sheet stops suggesting the last account's Bots (#5751).
            ai.nuphos.android.session.BotShareShortcuts.forgetAll(this)
            // The Bot widgets show Sign in to Nuphos, never the last account's posts (#5803).
            ai.nuphos.android.widget.BotWidgets.clear(this)
            // Downloaded attachments must not outlive the account that could read them.
            cacheDir.listFiles { file -> file.name.startsWith("transfer-") }?.forEach { it.deleteRecursively() }
        }
        authSession.awaitIdentityCleanup = { incomingShares.awaitIdle() }
        authSession.beforeSessionEnd = { pushNotifications.awaitUnregistered() }
        registerActivityLifecycleCallbacks(pushNotifications)
        ai.nuphos.android.phone.PhoneRuntime.install(this)
    }
}
