package ai.nuphos.phonecontrol

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Display
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

data class ScreenCapture(val source: String, val text: String, val jpeg: ByteArray?, val requestedImage: Boolean)

enum class ScreenTaskPhase { Approval, Waiting, Running, Done, Stopped, Failed }

data class ScreenTaskStatus(val teamId: String, val sessionId: String, val phase: ScreenTaskPhase)

interface ScreenChatHost {
    val screenChatVisible: StateFlow<Boolean>
    fun screenTaskStatuses(): Flow<ScreenTaskStatus?>
    fun openScreenChat(capture: ScreenCapture?, voice: Boolean = false)
    fun openScreenConversation(teamId: String, sessionId: String)
}

fun ScreenTaskPhase.label(): Int = when (this) {
    ScreenTaskPhase.Approval -> R.string.ball_approval
    ScreenTaskPhase.Waiting -> R.string.ball_waiting
    ScreenTaskPhase.Running -> R.string.ball_running
    ScreenTaskPhase.Done -> R.string.ball_done
    ScreenTaskPhase.Stopped -> R.string.ball_stopped
    ScreenTaskPhase.Failed -> R.string.ball_failed
}

internal fun screenExcerpt(elements: Collection<Element>): String = elements.asSequence()
    .map { it.text.ifBlank { it.description }.trim() }
    .filter { it.isNotEmpty() }.distinct().joinToString("\n") { it.take(8000) }.take(8000)
    .dropLastWhile { it.isHighSurrogate() }

internal data class ScreenContent(val text: String, val image: ByteArray?)

// The two sources fail independently, e.g. a canvas has no labels and a protected
// window may have labels but refuse a screenshot.
internal suspend fun screenContent(
    withImage: Boolean,
    read: suspend () -> String,
    recognize: suspend (ByteArray) -> String = ::recognizeScreen,
    screenshot: suspend () -> ByteArray?,
): ScreenContent? {
    val text = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (_: RuntimeException) {
        ""
    }
    val image = if (withImage || text.isBlank()) try {
        screenshot()
    } catch (e: CancellationException) {
        throw e
    } catch (_: RuntimeException) {
        null
    } else null
    if (text.isNotBlank()) return ScreenContent(text, image)
    if (image == null) return null
    val recognized = try {
        recognize(image).trim().take(8000).dropLastWhile { it.isHighSurrogate() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: RuntimeException) {
        ""
    }
    return ScreenContent(recognized, image)
}

/** Screen content is read after an explicit tap; the capsule reads only execution state. */
internal class ScreenBall(private val service: PhoneAccessibilityService) {
    private val host = service.application as ScreenChatHost
    private val wm = service.getSystemService(WindowManager::class.java)
    private val keyguard = service.getSystemService(KeyguardManager::class.java)
    private val prefs = service.getSharedPreferences("screen_ball", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private fun dp(value: Int) = (value * service.resources.displayMetrics.density).toInt()
    private val size = dp(48)
    @android.annotation.SuppressLint("RtlHardcoded") // The dock is selected in physical display coordinates.
    private val params = overlay(size, size, Gravity.TOP or Gravity.LEFT)
    private val icon = ImageView(service).apply {
        setImageDrawable(service.applicationInfo.loadIcon(service.packageManager))
        elevation = dp(4).toFloat()
        setPadding(dp(4), dp(4), dp(4), dp(4))
        alpha = 0.82f
        contentDescription = service.getString(R.string.ball_title)
    }
    private val capsuleParams = overlay(WindowManager.LayoutParams.WRAP_CONTENT, dp(48), Gravity.TOP)
    private val capsule = TextView(service).apply {
        gravity = Gravity.CENTER
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
        textSize = 13f
        setTextColor(0xFFFFFFFF.toInt())
        setPadding(dp(12), 0, dp(12), 0)
        visibility = View.GONE
    }
    private val appVisible = MutableStateFlow(false)
    private val screenAvailable = MutableStateFlow(!keyguard.isKeyguardLocked)
    private var task: ScreenTaskStatus? = null
    private var reviewOpened: String? = null
    private var capturing = false
    private var showProgress = false
    private var dragging = false
    private val screenEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            screenAvailable.value = intent.action != Intent.ACTION_SCREEN_OFF && !keyguard.isKeyguardLocked
        }
    }

    private fun overlay(width: Int, height: Int, alignment: Int) = WindowManager.LayoutParams(
        width, height, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_SECURE,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = alignment }

    private fun canShow() = scope.isActive && screenAvailable.value && !keyguard.isKeyguardLocked &&
        !appVisible.value && !host.screenChatVisible.value

    @android.annotation.SuppressLint("RtlHardcoded")
    private fun place() {
        val bounds = wm.currentWindowMetrics.bounds
        val left = prefs.getBoolean("left", false)
        params.x = if (left) dp(4) else (bounds.width() - size - dp(4)).coerceAtLeast(0)
        params.y = ((bounds.height() - size).coerceAtLeast(0) * prefs.getFloat("top", 0.35f)).toInt()
        if (icon.isAttachedToWindow) wm.updateViewLayout(icon, params)
        capsuleParams.gravity = Gravity.TOP or if (left) Gravity.LEFT else Gravity.RIGHT
        capsuleParams.x = (if (left) params.x + size else bounds.width() - params.x) + dp(6)
        capsuleParams.y = params.y + (size - capsuleParams.height) / 2
        capsule.maxWidth = minOf(dp(230), (bounds.width() - size - dp(24)).coerceAtLeast(1))
        if (capsule.isAttachedToWindow) wm.updateViewLayout(capsule, capsuleParams)
    }

    private fun render() {
        val visible = canShow()
        val review = PhoneConfirmation.pending.value
        val phase = task?.phase
        val label = when {
            review != null && review.id != reviewOpened -> R.string.ball_phone_review
            review != null -> null
            showProgress -> R.string.ball_reading
            else -> phase?.label()
        }
        icon.alpha = if (dragging || capturing || label != null) 1f else 0.82f
        icon.visibility = if (visible) View.VISIBLE else View.GONE
        capsule.visibility = if (visible && !dragging && label != null) View.VISIBLE else View.GONE
        if (label != null) {
            capsule.setText(label)
            val color = when {
                review != null || phase == ScreenTaskPhase.Approval || phase == ScreenTaskPhase.Waiting -> 0xFF754413.toInt()
                phase == ScreenTaskPhase.Failed -> 0xFF862F33.toInt()
                phase == ScreenTaskPhase.Done -> 0xFF276344.toInt()
                else -> 0xFF27324B.toInt()
            }
            val pill = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(color) }
            capsule.background = android.graphics.drawable.InsetDrawable(pill, 0, dp(6), 0, dp(6))
            capsule.setPadding(dp(12), 0, dp(12), 0)
        }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    fun show() {
        place()
        val slop = ViewConfiguration.get(service).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var x = 0
        var y = 0
        icon.setOnClickListener { capture(false) }
        icon.setOnLongClickListener {
            if (!canShow() || capturing) return@setOnLongClickListener false
            host.openScreenChat(null, voice = true)
            true
        }
        val gestures = GestureDetector(service, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event: MotionEvent) = true
            override fun onSingleTapConfirmed(event: MotionEvent) = icon.performClick()
            override fun onDoubleTapEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_UP) capture(true)
                return true
            }
            override fun onLongPress(event: MotionEvent) { icon.performLongClick() }
        })
        icon.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    x = params.x
                    y = params.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true
                        val cancel = MotionEvent.obtain(event)
                        try { cancel.action = MotionEvent.ACTION_CANCEL; gestures.onTouchEvent(cancel) }
                        finally { cancel.recycle() }
                        render()
                    }
                    if (dragging) {
                        val bounds = wm.currentWindowMetrics.bounds
                        params.x = (x + dx.toInt()).coerceIn(0, (bounds.width() - size).coerceAtLeast(0))
                        params.y = (y + dy.toInt()).coerceIn(0, (bounds.height() - size).coerceAtLeast(0))
                        wm.updateViewLayout(icon, params)
                    }
                }
            }
            if (!dragging) gestures.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                if (dragging && event.actionMasked == MotionEvent.ACTION_UP) {
                    val bounds = wm.currentWindowMetrics.bounds
                    prefs.edit {
                        putBoolean("left", params.x + size / 2 < bounds.width() / 2)
                        putFloat("top", (params.y.toFloat() / (bounds.height() - size).coerceAtLeast(1)).coerceIn(0f, 1f))
                    }
                }
                dragging = false
                place()
                render()
            }
            true
        }
        capsule.setOnClickListener {
            if (!canShow() || capturing) return@setOnClickListener
            val review = PhoneConfirmation.pending.value
            if (review != null) {
                if (PhoneControlHost.openPendingReview(service)) reviewOpened = review.id
                render()
            } else {
                task?.let { host.openScreenConversation(it.teamId, it.sessionId) }
            }
        }
        wm.addView(icon, params)
        wm.addView(capsule, capsuleParams)
        service.registerReceiver(screenEvents, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }, Context.RECEIVER_NOT_EXPORTED)
        scope.launch {
            combine(appVisible, screenAvailable, host.screenChatVisible) { foreground, unlocked, chat ->
                !foreground && unlocked && !chat
            }.collectLatest { visible ->
                task = null
                render()
                if (visible) host.screenTaskStatuses().collect { status -> task = status; render() }
            }
        }
        scope.launch { PhoneConfirmation.pending.collect { render() } }
    }

    fun foreground(appVisible: Boolean) {
        this.appVisible.value = appVisible
        render()
    }

    fun close() {
        scope.cancel()
        service.unregisterReceiver(screenEvents)
        if (capsule.parent != null) wm.removeViewImmediate(capsule)
        if (icon.parent != null) wm.removeViewImmediate(icon)
    }

    private fun activeWindow(): AccessibilityWindowInfo? {
        service.clearCache()
        val active = service.windowsOnAllDisplays[Display.DEFAULT_DISPLAY].orEmpty().firstOrNull { it.isActive }
        return active?.takeIf { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
    }

    private fun capture(withImage: Boolean) {
        if (capturing || !canShow()) return
        capturing = true
        render()
        scope.launch {
            val loading = launch {
                delay(250)
                showProgress = true
                render()
            }
            try {
                val window = activeWindow()
                val root = window?.root
                val source = root?.packageName?.toString()?.takeIf { it.isNotBlank() }
                if (window == null || root == null || source == null || source == service.packageName) {
                    if (canShow()) host.openScreenChat(null)
                    return@launch
                }
                val content = screenContent(
                    withImage,
                    read = { screenExcerpt(capture(root, StableIds()).elements.values) },
                    screenshot = { if (Build.VERSION.SDK_INT >= 34) windowJpeg(service, window.id) else null },
                )
                val now = activeWindow()
                if (canShow() && now?.id == window.id && now.root?.packageName?.toString() == source) {
                    host.openScreenChat(ScreenCapture(source, content?.text.orEmpty(), content?.image, withImage))
                } else if (canShow()) {
                    host.openScreenChat(null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                if (canShow()) host.openScreenChat(null)
            } finally {
                loading.cancel()
                showProgress = false
                capturing = false
                render()
            }
        }
    }
}
