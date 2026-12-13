// SPDX-License-Identifier: Apache-2.0
// User service binding adapted from DSH-Android's ShizukuShell.kt (f38c8bc).
package ai.nuphos.phonecontrol

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.RemoteException
import android.view.Display
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

internal data class ShizukuTask(val taskId: Int, val displayId: Int, val packageName: String) {
    constructor(result: Bundle) : this(
        result.getInt("taskId"), result.getInt("displayId"), checkNotNull(result.getString("packageName")),
    )

    fun bundle() = Bundle().apply {
        putInt("taskId", taskId)
        putInt("displayId", displayId)
        putString("packageName", packageName)
    }
}

internal class ShizukuMoveFailure(message: String, val observed: ShizukuTask) : IllegalStateException(message)

internal object ShizukuDisplay {
    private val lifecycle = Mutex()
    @Volatile private var session: Session? = null

    private fun serviceArgs(context: Context): Shizuku.UserServiceArgs {
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()
        }.getOrDefault(1)
        return Shizuku.UserServiceArgs(ComponentName(context.packageName, ShizukuDisplayService::class.java.name))
            .tag("display-${android.os.Process.myUid()}").daemon(false).processNameSuffix("display")
            .debuggable(BuildConfig.DEBUG).version(version)
    }

    fun unavailableReason(): String? {
        if (Build.VERSION.SDK_INT < 34) return "virtual_display_unsupported"
        if (!Shizuku.pingBinder()) return "shizuku_unavailable"
        return try {
            when {
                Shizuku.getVersion() < 13 -> "virtual_display_unsupported"
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> "shizuku_permission_denied"
                else -> null
            }
        } catch (_: RuntimeException) {
            "shizuku_unavailable"
        }
    }

    fun requestPermission(requestCode: Int) {
        val reason = unavailableReason()
        if (reason == null) return
        check(reason == "shizuku_permission_denied") { checkNotNull(reason) }
        try {
            Shizuku.requestPermission(requestCode)
        } catch (error: RuntimeException) {
            throw IllegalStateException("shizuku_unavailable", error)
        }
    }

    fun isAlive(displayId: Int): Boolean {
        val current = session ?: return false
        return current.displayId == displayId && !current.lost &&
            unavailableReason() == null && current.binder.asBinder().pingBinder() && current.displayOn()
    }

    suspend fun create(context: Context, onLost: (Int) -> Unit): Int = withContext(Dispatchers.Main.immediate) {
        lifecycle.withLock {
            check(session == null) { "virtual_display_busy" }
            unavailableReason()?.let { error(it) }
            val app = context.applicationContext
            val displays = app.getSystemService(DisplayManager::class.java)
            val deviceDisplay = checkNotNull(displays.getDisplay(Display.DEFAULT_DISPLAY)) { "virtual_display_create_failed" }
            @Suppress("DEPRECATION")
            val metrics = android.util.DisplayMetrics().also { deviceDisplay.getRealMetrics(it) }
            val ready = CompletableDeferred<IShizukuDisplay>()
            val binding = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    ready.complete(IShizukuDisplay.Stub.asInterface(service))
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    ready.completeExceptionally(IllegalStateException("shizuku_unavailable"))
                }
            }
            val userServiceArgs = serviceArgs(app)
            var current: Session? = null
            try {
                try {
                    Shizuku.bindUserService(userServiceArgs, binding)
                } catch (error: RuntimeException) {
                    throw IllegalStateException("shizuku_unavailable", error)
                }
                val binder = withTimeoutOrNull(30_000) { ready.await() } ?: error("shizuku_service_timeout")
                // Keep ownership of a successfully created display even if Enable is cancelled mid-call.
                withContext(NonCancellable) {
                    val owner = Binder()
                    val id = withContext(Dispatchers.IO) {
                        remote { binder.createDisplay(owner, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi) }
                    }
                    check(id > Display.DEFAULT_DISPLAY) { "virtual_display_create_failed" }
                    current = Session(app, displays, binder, binding, userServiceArgs, owner, id, onLost)
                }
                val created = checkNotNull(current)
                check(withTimeoutOrNull(2_000) {
                    while (!created.displayOn() && binder.asBinder().isBinderAlive) delay(50)
                    created.displayOn()
                } == true) { "virtual_display_create_failed" }
                session = created
                created.watch()
                check(isAlive(created.displayId)) { "virtual_display_lost" }
                created.displayId
            } catch (error: Exception) {
                session = null
                withContext(NonCancellable) {
                    if (current != null) runCatching { current.close() } else unbind(userServiceArgs, binding)
                }
                throw error
            }
        }
    }

    suspend fun release(displayId: Int) = withContext(NonCancellable + Dispatchers.Main.immediate) {
        lifecycle.withLock {
            val current = session ?: return@withLock
            if (current.displayId != displayId) return@withLock
            session = null
            current.close()
        }
    }

    suspend fun foreground(displayId: Int): ShizukuTask? = call(displayId, allowMain = true) {
        it.foreground(displayId)?.let(::ShizukuTask)
    }

    suspend fun launch(displayId: Int, component: ComponentName): ShizukuTask = call(displayId) {
        ShizukuTask(it.launch(displayId, component))
    }

    suspend fun move(task: ShizukuTask, toDisplayId: Int): ShizukuTask {
        val virtualId = if (toDisplayId == Display.DEFAULT_DISPLAY) task.displayId else toDisplayId
        return call(virtualId) {
            val result = it.move(task.taskId, task.displayId, task.packageName, toDisplayId)
            val observed = ShizukuTask(result)
            result.getString("moveError")?.let { reason -> throw ShizukuMoveFailure(reason, observed) }
            observed
        }
    }

    suspend fun back(displayId: Int) = call(displayId) {
        val task = it.foreground(displayId)?.let(::ShizukuTask) ?: error("virtual_display_target_changed")
        it.back(displayId, task.taskId, task.packageName)
    }

    suspend fun capture(displayId: Int, maxWidth: Int = 720): ByteArray = call(displayId) {
        val task = it.foreground(displayId)?.let(::ShizukuTask) ?: error("virtual_display_target_changed")
        it.capture(displayId, task.taskId, task.packageName, maxWidth) ?: error("screenshot_unavailable")
    }

    private suspend fun <T> call(displayId: Int, allowMain: Boolean = false, action: (IShizukuDisplay) -> T): T =
        withContext(Dispatchers.IO) {
            val current = checkNotNull(session) { "virtual_display_lost" }
            check((allowMain && displayId == Display.DEFAULT_DISPLAY) || displayId == current.displayId) { "virtual_display_lost" }
            check(isAlive(current.displayId)) { "virtual_display_lost" }
            remote { action(current.binder) }
        }

    private inline fun <T> remote(action: () -> T): T = try {
        action()
    } catch (error: RemoteException) {
        throw IllegalStateException("virtual_display_lost", error)
    }

    private fun unbind(args: Shizuku.UserServiceArgs, binding: ServiceConnection) {
        runCatching { Shizuku.unbindUserService(args, binding, true) }
        // Shizuku removes the cached client callbacks only with remove=false.
        runCatching { Shizuku.unbindUserService(args, binding, false) }
    }

    private class Session(
        val context: Context,
        val displays: DisplayManager,
        val binder: IShizukuDisplay,
        val binding: ServiceConnection,
        val userServiceArgs: Shizuku.UserServiceArgs,
        @Suppress("unused") val owner: IBinder,
        val displayId: Int,
        val onLost: (Int) -> Unit,
    ) : DisplayManager.DisplayListener, IBinder.DeathRecipient {
        @Volatile var lost = false
            private set

        private val shizukuDied = Shizuku.OnBinderDeadListener { binderDied() }

        fun displayOn() = displays.getDisplay(displayId)?.state == Display.STATE_ON

        fun watch() {
            Shizuku.addBinderDeadListener(shizukuDied)
            binder.asBinder().linkToDeath(this, 0)
            displays.registerDisplayListener(this, android.os.Handler(context.mainLooper))
        }

        suspend fun close() {
            lost = true
            Shizuku.removeBinderDeadListener(shizukuDied)
            runCatching { binder.asBinder().unlinkToDeath(this, 0) }
            displays.unregisterDisplayListener(this)
            try {
                withContext(Dispatchers.IO) {
                    if (binder.asBinder().pingBinder()) remote { binder.releaseDisplay(displayId) }
                }
            } finally {
                unbind(userServiceArgs, binding)
            }
        }

        override fun binderDied() = context.mainExecutor.execute { markLost() }

        override fun onDisplayAdded(id: Int) = Unit
        override fun onDisplayRemoved(id: Int) { if (id == displayId) markLost() }
        override fun onDisplayChanged(id: Int) { if (id == displayId && !displayOn()) markLost() }

        private fun markLost() {
            if (session !== this || lost) return
            lost = true
            onLost(displayId)
        }
    }
}
