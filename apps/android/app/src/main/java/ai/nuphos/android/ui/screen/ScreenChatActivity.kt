package ai.nuphos.android.ui.screen

import ai.nuphos.android.NuphosApplication
import ai.nuphos.android.R
import ai.nuphos.android.data.NuphosApi
import ai.nuphos.android.model.ComposerAttachment
import ai.nuphos.android.model.ComposerSubmission
import ai.nuphos.android.ui.chat.PhonePendingConfirmationBanner
import ai.nuphos.android.ui.theme.NuphosTheme
import ai.nuphos.android.voice.VoiceAccess
import ai.nuphos.android.voice.VoiceInput
import ai.nuphos.android.voice.VoiceMic
import ai.nuphos.android.voice.VoiceRecordingBar
import ai.nuphos.android.voice.appendDictation
import ai.nuphos.android.voice.deviceVoiceServices
import ai.nuphos.phonecontrol.PhoneControlHost
import ai.nuphos.phonecontrol.ScreenCapture
import ai.nuphos.phonecontrol.ScreenTaskPhase
import ai.nuphos.phonecontrol.label
import android.Manifest
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.PersistableBundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material.icons.rounded.Check
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ai.nuphos.phonecontrol.R as BallR

/** A separate translucent task keeps the app that was on screen behind the panel. */
class ScreenChatActivity : ComponentActivity() {
    private val app get() = application as NuphosApplication
    private var panel by mutableStateOf<ScreenChats.Request?>(null)
    private var startListening = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        showRequest(intent, listen = savedInstanceState == null)
        setContent {
            val request = panel ?: return@setContent
            NuphosTheme {
                key(request.id) { ScreenChatPanel(request, startListening) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        showRequest(intent, listen = true)
    }

    private fun showRequest(intent: Intent, listen: Boolean) {
        val request = app.screenChats.request(intent.getLongExtra(REQUEST, 0))
        if (request == null || getSystemService(KeyguardManager::class.java).isKeyguardLocked ||
            !PhoneControlHost.screenBallEnabled(this)) {
            request?.let { app.screenChats.dismiss(it.id) }
            finish()
            return
        }
        startListening = listen && request.voice
        panel = request
    }

    override fun onStart() {
        super.onStart()
        if (!isFinishing) app.screenChats.visible.value = true
    }

    override fun onStop() {
        app.screenChats.visible.value = false
        super.onStop()
        if (!isChangingConfigurations) finish()
    }

    override fun onDestroy() {
        if (isFinishing) panel?.let { app.screenChats.dismiss(it.id) }
        super.onDestroy()
    }

    private fun copyReply(text: String) {
        val label = getString(BallR.string.ball_copy_reply)
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text).apply {
            description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        })
    }

    @Composable
    private fun ScreenChatPanel(request: ScreenChats.Request, listen: Boolean) {
        val chats = app.screenChats
        val workspace = request.workspace
        val valid = chats.current(workspace)
        LaunchedEffect(valid) { if (!valid) finish() }
        if (!valid) return

        val scope = rememberCoroutineScope()
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val defaultId = remember(workspace) { ScreenBotPreference(app, workspace).read() }
        var useDefault by remember { mutableStateOf(defaultId != null) }
        var thread by remember { mutableStateOf(if (useDefault) null else chats.recent(workspace)) }
        var chosen by remember { mutableStateOf<ScreenTarget?>(null) }
        val target = if (useDefault) screenBots(workspace.store.bots, workspace.team)
            .firstOrNull { it.sessionId == defaultId }?.let { app.screenBotTarget(it, workspace.team) }
        else chosen
        val missingDefault = useDefault && target == null
        var resolving by remember { mutableStateOf(missingDefault) }
        var targets by remember { mutableStateOf(emptyList<ScreenTarget>()) }
        var selecting by remember { mutableStateOf(false) }
        var sending by remember { mutableStateOf(false) }
        var problem by remember { mutableStateOf<String?>(null) }
        var text by remember { mutableStateOf("") }
        var capture by remember { mutableStateOf(request.capture) }
        var includeText by remember { mutableStateOf(!capture?.text.isNullOrBlank()) }
        var includeImage by remember {
            mutableStateOf(capture?.jpeg != null && (capture?.requestedImage == true || capture?.text.isNullOrBlank()))
        }
        val shown = if (missingDefault) null else thread
        fun choose(next: ScreenTarget?, existing: ScreenChats.Thread?) {
            useDefault = false
            chosen = next
            thread = existing
            selecting = false
            problem = null
        }
        val service = remember { deviceVoiceServices(this@ScreenChatActivity) }
        val voice = remember {
            val token = app.authSession.token.orEmpty()
            fun active() = chats.current(workspace) && !isFinishing &&
                !getSystemService(KeyguardManager::class.java).isKeyguardLocked
            VoiceInput(service, scope, VoiceAccess(token, workspace.team, ::active,
                unauthorized = { if (active()) app.authSession.signOut(NuphosApi.Failure.Unauthorized.message) })) { words ->
                if (active() && !sending) {
                    text = appendDictation(text, words).take(MAX_QUESTION)
                    true
                } else false
            }
        }
        val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), voice::permissionResult)
        fun startVoice() {
            if (!voice.available || voice.active || sending) return
            focus.clearFocus()
            keyboard?.hide()
            voice.awaitingPermission()
            try {
                if (service.microphonePermissionGranted()) voice.permissionResult(true)
                else microphone.launch(Manifest.permission.RECORD_AUDIO)
            } catch (_: IllegalStateException) {
                voice.cancel()
                voice.error = getString(R.string.composer_voice_start_failed)
            }
        }
        LaunchedEffect(Unit) { if (listen) startVoice() }
        DisposableEffect(voice) { onDispose { voice.cancel() } }
        BackHandler(voice.active) { voice.cancel() }

        LaunchedEffect(workspace) {
            targets = app.screenTargets()
            if (!workspace.store.channelsLoaded || missingDefault) {
                workspace.store.loadChannels()
                if (chats.current(workspace)) targets = app.screenTargets()
            }
            resolving = false
        }
        LaunchedEffect(useDefault, target, workspace.store.channels) {
            if (useDefault && target != null && thread == null) thread = chats.existing(workspace, target)
        }
        LaunchedEffect(shown) {
            val session = shown ?: return@LaunchedEffect
            chats.load(session)
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { chats.follow(session) }
        }

        val jpeg = if (includeImage) capture?.jpeg else null
        val screenText = if (includeText) capture?.text.orEmpty() else ""
        val hasPayload = text.isNotBlank() || screenText.isNotBlank() || jpeg != null
        val inputEnabled = !sending && !voice.active
        val phase = shown?.let(chats::currentPhase)
        val canSend = !missingDefault && hasPayload && inputEnabled && shown?.writable != false && phase != ScreenTaskPhase.Approval
        val unavailable = stringResource(BallR.string.ball_destination_unavailable)
        val sendFailed = stringResource(BallR.string.ball_send_failed)
        val screenHeading = capture?.let { stringResource(BallR.string.ball_context, it.source) }
        fun body() = screenQuestion(text, screenHeading, screenText, jpeg != null)

        fun openChat(id: String) {
            if (!chats.current(workspace)) return
            app.openScreenConversation(workspace.team, id)
            finish()
        }

        fun send() {
            if (!canSend || sending || voice.active || !chats.current(workspace)) return
            val destination = target
            val submission = ComposerSubmission(body(), jpeg?.let {
                listOf(ComposerAttachment(name = "screen.jpg", kind = ComposerAttachment.Kind.Image(it)))
            }.orEmpty())
            sending = true
            problem = null
            keyboard?.hide()
            scope.launch {
                try {
                    val session = shown ?: chats.destination(workspace, destination)?.also { chats.load(it) }
                    if (session == null) {
                        problem = unavailable
                    } else if (chats.send(session, submission)) {
                        choose(destination, session)
                        text = ""
                        capture = null
                        includeText = false
                        includeImage = false
                    } else {
                        choose(destination, session)
                        problem = session.error ?: sendFailed
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    problem = sendFailed
                } finally {
                    sending = false
                }
            }
        }

        val messages = shown?.messages().orEmpty()
        val task = (shown as? ScreenChats.Thread.Task)?.session
        val botThread = shown as? ScreenChats.Thread.Bot
        val bot = botThread?.session
        val draftTarget = target ?: botThread?.target
        val canDraft = !missingDefault && draftTarget?.taskId == null && (shown == null || botThread != null)
        val transcript = key(shown?.id) { rememberLazyListState() }
        // Reverse layout keeps the tail visible without jumping while reading an older reply.
        LaunchedEffect(messages.lastOrNull()?.id) {
            if (messages.lastOrNull()?.reply == false) transcript.scrollToItem(0)
        }
        BoxWithConstraints(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding(),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Box(Modifier.fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f))
                .clickable(enabled = text.isBlank() && !sending && !voice.active) { finish() })
            Surface(
                modifier = Modifier.padding(10.dp).widthIn(max = 560.dp).fillMaxWidth().heightIn(max = (maxHeight - 20.dp).coerceAtLeast(0.dp)),
                shape = MaterialTheme.shapes.extraLarge,
                shadowElevation = 12.dp,
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            TextButton(onClick = { selecting = true }, enabled = inputEnabled,
                                contentPadding = PaddingValues(horizontal = 6.dp)) {
                                val title = when {
                                    missingDefault -> stringResource(if (resolving) R.string.chats_loading else BallR.string.ball_missing_bot)
                                    useDefault -> target?.label.orEmpty()
                                    else -> shown?.title?.takeIf(String::isNotBlank) ?: target?.label ?: stringResource(R.string.chat_new_task)
                                }
                                Text(title,
                                    Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Icon(Icons.Rounded.ExpandMore, stringResource(BallR.string.ball_target), Modifier.size(20.dp))
                            }
                            DropdownMenu(expanded = selecting, onDismissRequest = { selecting = false }, modifier = Modifier.heightIn(max = 340.dp)) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.chat_new_task)) }, onClick = {
                                    choose(null, null)
                                })
                                chats.recent(workspace)?.takeIf { it !== shown }?.let { recent ->
                                    DropdownMenuItem(text = { Text(recent.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, onClick = {
                                        choose(null, recent)
                                    })
                                }
                                targets.forEach { choice ->
                                    DropdownMenuItem(text = { Text(choice.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }, onClick = {
                                        choose(choice, chats.existing(workspace, choice))
                                    })
                                }
                                HorizontalDivider()
                                DropdownMenuItem(text = { Text(stringResource(BallR.string.ball_off)) }, onClick = {
                                    PhoneControlHost.setScreenBall(this@ScreenChatActivity, false)
                                    finish()
                                })
                            }
                        }
                        if (canDraft) TextButton(modifier = Modifier.widthIn(max = 108.dp), enabled = inputEnabled && hasPayload, onClick = {
                            if (chats.current(workspace)) {
                                app.openScreenDraft(body(), jpeg, draftTarget)
                                finish()
                            }
                        }) { Text(stringResource(BallR.string.ball_draft), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        if (shown != null) IconButton(onClick = { openChat(shown.id) }) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, stringResource(BallR.string.ball_open_chat), Modifier.size(20.dp))
                        }
                        IconButton(onClick = { finish() }) {
                            Icon(Icons.Rounded.Close, stringResource(R.string.shell_close), Modifier.size(20.dp))
                        }
                    }
                    PhonePendingConfirmationBanner()
                    if (phase == ScreenTaskPhase.Approval || phase == ScreenTaskPhase.Waiting) {
                        TextButton(onClick = {
                            openChat(shown.id)
                        }) { Text(stringResource(phase.label())) }
                    }
                    if (messages.isNotEmpty() || phase == ScreenTaskPhase.Running || capture != null) {
                        LazyColumn(
                            Modifier.weight(1f, fill = false).fillMaxWidth(),
                            state = transcript, reverseLayout = true,
                            contentPadding = PaddingValues(vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            capture?.let { current ->
                                item(key = "screen-context") {
                                    CapturePreview(current, includeText, { includeText = it }, includeImage, { includeImage = it }, inputEnabled)
                                }
                            }
                            if (phase == ScreenTaskPhase.Running) item(key = "screen-running") {
                                Row(Modifier.padding(start = 8.dp, top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                    Text(stringResource(phase.label()), style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            items(messages.asReversed(), key = { it.id }) { message ->
                                MessageBubble(message, onCopy = { if (chats.current(workspace)) copyReply(message.text) })
                            }
                        }
                    }
                    val error = problem ?: voice.error ?: shown?.error ?: unavailable.takeIf { missingDefault && !resolving }
                    if (error != null) Text(error, Modifier.padding(start = 6.dp), color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    when {
                        task?.uploadDraft != null && task.uploadError != null -> TextButton(onClick = task::retryUpload) { Text(stringResource(R.string.chat_retry)) }
                        task?.canRetryRejected == true -> TextButton(onClick = task::retryRejected) { Text(stringResource(R.string.chat_retry)) }
                        task?.runtimeRecoveryRequired == true -> TextButton(onClick = { task.recoverRuntime() }) { Text(stringResource(R.string.chat_check_delivery)) }
                        bot?.wakeFailed == true -> TextButton(onClick = { bot.retryBoxWake(app.incomingShareScope) }) { Text(stringResource(R.string.chat_retry)) }
                        botThread != null && bot?.unsent != null && botThread.writable -> TextButton(onClick = {
                            bot.unsent?.let { if (chats.send(botThread, it)) bot.unsent = null }
                        }) { Text(stringResource(R.string.chat_retry)) }
                    }
                    if (voice.active) {
                        VoiceRecordingBar(voice, taskComposer = false)
                    } else {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 6.dp)
                                .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(24.dp))
                                .padding(horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            VoiceMic(taskComposer = true, enabled = inputEnabled, onClick = ::startVoice)
                            TextField(
                                value = text, onValueChange = { text = it.take(MAX_QUESTION); problem = null },
                                enabled = inputEnabled, maxLines = 3, modifier = Modifier.weight(1f),
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                                    disabledContainerColor = Color.Transparent, focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent, disabledIndicatorColor = Color.Transparent,
                                ),
                                placeholder = { Text(stringResource(if (capture == null) R.string.composer_send_a_message_hint
                                    else BallR.string.ball_question), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            )
                            FilledIconButton(onClick = ::send, enabled = canSend) {
                                if (sending) CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp)
                                else Icon(painterResource(R.drawable.composer_lucide_arrow_up),
                                    stringResource(BallR.string.ball_send), Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        internal const val REQUEST = "screen_chat_request"
        private const val MAX_QUESTION = 4000
    }
}

@Composable
private fun CapturePreview(
    capture: ScreenCapture,
    includeText: Boolean,
    toggleText: (Boolean) -> Unit,
    includeImage: Boolean,
    toggleImage: (Boolean) -> Unit,
    enabled: Boolean,
) {
    val jpeg = capture.jpeg
    if (capture.text.isBlank() && jpeg == null && !capture.requestedImage) {
        Text(stringResource(BallR.string.ball_unavailable), Modifier.padding(horizontal = 6.dp),
            style = MaterialTheme.typography.bodySmall)
        return
    }
    val context = LocalContext.current
    val source = remember(capture.source) {
        val pm = context.packageManager
        try {
            pm.getApplicationLabel(pm.getApplicationInfo(capture.source, 0)).toString()
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            capture.source
        }
    }
    var expanded by remember(capture) { mutableStateOf(false) }
    val bitmap by produceState<ImageBitmap?>(null, jpeg, includeImage) {
        value = if (jpeg == null || !includeImage) null else withContext(Dispatchers.Default) {
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size,
                BitmapFactory.Options().apply { inSampleSize = 2 })?.asImageBitmap()
        }
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(source, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (includeText || includeImage) {
                    TextButton(onClick = { expanded = true }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                        Text(stringResource(BallR.string.ball_preview))
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (includeImage) bitmap?.let {
                    Image(it, stringResource(BallR.string.ball_image), Modifier.size(48.dp).clickable { expanded = true },
                        contentScale = ContentScale.Fit)
                }
                if (includeText) Text(capture.text, Modifier.weight(1f).clickable { expanded = true },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (capture.text.isNotBlank()) ContextChip(BallR.string.ball_text, includeText, enabled, toggleText)
                if (jpeg != null) ContextChip(BallR.string.ball_image, includeImage, enabled, toggleImage)
            }
            if (jpeg == null && capture.requestedImage) {
                Text(stringResource(BallR.string.ball_no_image), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (expanded) AlertDialog(
        onDismissRequest = { expanded = false },
        title = { Text(source) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (includeImage) bitmap?.let {
                    Image(it, stringResource(BallR.string.ball_image), Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
                }
                if (includeText) SelectionContainer { Text(capture.text) }
            }
        },
        confirmButton = { TextButton(onClick = { expanded = false }) { Text(stringResource(R.string.done)) } },
    )
}

@Composable
private fun ContextChip(label: Int, selected: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    FilterChip(selected = selected, onClick = { onChange(!selected) }, enabled = enabled,
        label = { Text(stringResource(label)) },
        leadingIcon = if (selected) ({ Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) }) else null)
}

@Composable
private fun MessageBubble(message: ScreenChats.Message, onCopy: () -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (message.reply) Alignment.Start else Alignment.End) {
        Surface(
            color = if (message.reply) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.primaryContainer,
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.widthIn(max = 440.dp),
        ) {
            var expanded by remember(message.id) { mutableStateOf(false) }
            var overflow by remember(message.id) { mutableStateOf(false) }
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                SelectionContainer {
                    Text(message.text, style = MaterialTheme.typography.bodyMedium,
                        maxLines = if (message.reply || expanded) Int.MAX_VALUE else 4,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { if (!expanded && !message.reply) overflow = it.hasVisualOverflow })
                }
                if (overflow) TextButton(onClick = { expanded = !expanded }) {
                    Text(stringResource(if (expanded) R.string.chats_show_less else R.string.chats_show_more))
                }
            }
        }
        if (message.reply) IconButton(onClick = onCopy) {
            Icon(Icons.Rounded.ContentCopy, stringResource(BallR.string.ball_copy_reply), Modifier.size(16.dp))
        }
    }
}
