// SPDX-License-Identifier: Apache-2.0
// Shell context and task query adapted from DSH-Android's ShellIdentity.kt and ShellUserService.kt (f38c8bc).
package ai.nuphos.phonecontrol

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.TaskInfo
import android.content.AttributionSource
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.view.Display
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import java.io.File
import java.util.concurrent.TimeUnit

@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
internal class ShizukuPlatform(private val app: Context) {
    val context: Context = ShellContext.create()
    private val userId = app.applicationInfo.uid / 100_000
    private val taskManager by lazy {
        checkNotNull(Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null))
    }
    private val getTasks by lazy {
        taskManager.javaClass.getMethod("getTasks", Int::class.java, Boolean::class.java, Boolean::class.java, Int::class.java)
    }
    private val taskDisplay by lazy { TaskInfo::class.java.getField("displayId") }
    private val taskUser by lazy { TaskInfo::class.java.getField("userId") }
    private val taskVisible by lazy { TaskInfo::class.java.getField("isVisible") }

    fun appUid(packageName: String): Int = app.packageManager.getApplicationInfo(packageName, 0).uid

    fun isolatableAppUid(packageName: String): Int {
        val pm = app.packageManager
        val info = pm.getApplicationInfo(packageName, 0)
        demand(Process.isApplicationUid(info.uid), "virtual_display_audio_unsupported")
        if (Build.VERSION.SDK_INT >= 35) {
            // HardeningEnforcer exempts legacy targets; AudioService can exempt privileged callers.
            val privileged = listOf("MODIFY_AUDIO_ROUTING", "MODIFY_AUDIO_SETTINGS_PRIVILEGED").any {
                pm.checkPermission("android.permission.$it", packageName) == PackageManager.PERMISSION_GRANTED
            }
            demand(info.targetSdkVersion >= 35 && !privileged, "virtual_display_audio_unsupported")
        }
        return info.uid
    }

    fun tasks(): List<Task> {
        val rows = getTasks.invoke(taskManager, Int.MAX_VALUE, false, false, Display.INVALID_DISPLAY) as List<*>
        return rows.mapNotNull {
            val info = it as ActivityManager.RunningTaskInfo
            if (taskUser.getInt(info) != userId) return@mapNotNull null
            val top = info.topActivity?.packageName ?: return@mapNotNull null
            val target = ShizukuTask(info.taskId, taskDisplay.getInt(info), top)
            Task(target, setOfNotNull(top, info.baseActivity?.packageName), taskVisible.getBoolean(info))
        }
    }

    fun hideIme(displayId: Int) {
        val windowManager = checkNotNull(Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null))
        windowManager.javaClass.getMethod("setDisplayImePolicy", Int::class.java, Int::class.java).invoke(windowManager, displayId, 2)
    }

    fun launch(component: ComponentName, displayId: Int, newTask: Boolean) {
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or (if (newTask) Intent.FLAG_ACTIVITY_MULTIPLE_TASK else 0)
        val process = ProcessBuilder("/system/bin/am", "start", "--user", userId.toString(), "--display", displayId.toString(),
            "-a", Intent.ACTION_MAIN, "-c", Intent.CATEGORY_LAUNCHER, "-n", component.flattenToString(), "-f", flags.toString())
            .redirectErrorStream(true).redirectOutput(File("/dev/null")).start()
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            throw ShizukuDisplayFailure("virtual_display_launch_failed")
        }
        demand(process.exitValue() == 0, "virtual_display_launch_failed")
    }

    fun move(taskId: Int, displayId: Int) {
        taskManager.javaClass.getMethod("moveRootTaskToDisplay", Int::class.java, Int::class.java)
            .invoke(taskManager, taskId, displayId)
    }

    fun back(displayId: Int, targetUid: Int) {
        val input = Class.forName("android.hardware.input.InputManagerGlobal")
        val manager = input.getMethod("getInstance").invoke(null)
        val inject = input.getMethod("injectInputEvent", InputEvent::class.java, Int::class.java, Int::class.java)
        val setDisplay = KeyEvent::class.java.getMethod("setDisplayId", Int::class.java)
        val downTime = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val event = KeyEvent(downTime, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_BACK, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
            setDisplay.invoke(event, displayId)
            demand(inject.invoke(manager, event, WAIT_FOR_FINISH, targetUid) == true, "virtual_display_back_failed")
        }
    }

    fun requireAudioPrivileges() {
        val granted = listOf("MODIFY_AUDIO_ROUTING", "MANAGE_APP_OPS_MODES", "GET_APP_OPS_STATS").all {
            context.checkSelfPermission("android.permission.$it") == PackageManager.PERMISSION_GRANTED
        }
        demand(granted, "virtual_display_audio_unavailable")
    }

    fun isPlaying(uid: Int): Boolean = try {
        val type = AudioPlaybackConfiguration::class.java
        val playing = type.getMethod("isActive")
        val owner = type.getMethod("getClientUid")
        context.getSystemService(AudioManager::class.java).activePlaybackConfigurations.any {
            owner.invoke(it) == uid && playing.invoke(it) == true
        }
    } catch (_: Exception) {
        throw ShizukuDisplayFailure("virtual_display_audio_unavailable")
    }

    data class Task(val target: ShizukuTask, val packages: Set<String>, val visible: Boolean) {
        fun includes(packageName: String) = packageName in packages
    }

    private class ShellContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName() = "com.android.shell"
        override fun getOpPackageName() = packageName
        override fun getAttributionTag(): String? = null
        override fun getApplicationContext(): Context = this
        override fun getAttributionSource(): AttributionSource =
            AttributionSource.Builder(Process.myUid()).setPackageName(packageName).build()

        // DisplayManager caches its creating context, which must report the shell package.
        private val displays by lazy {
            DisplayManager::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }.newInstance(this)
        }

        override fun getSystemService(name: String): Any? =
            if (name == DISPLAY_SERVICE) displays else super.getSystemService(name)

        companion object {
            fun create(): ShellContext {
                val type = Class.forName("android.app.ActivityThread")
                val thread = type.getMethod("currentActivityThread").invoke(null)
                return ShellContext(type.getMethod("getSystemContext").invoke(thread) as Context)
            }
        }
    }

    private companion object {
        const val WAIT_FOR_FINISH = 2
    }
}
