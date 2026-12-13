package ai.nuphos.phonecontrol

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.os.Build
import android.os.PowerManager
import android.provider.AlarmClock
import android.provider.Settings
import org.json.JSONObject

internal object PhoneExtras {
    private val system = setOf("device_status", "volume_set", "brightness_set", "sound_mode", "dnd_set",
        "flashlight", "alarm_set", "alarm_show", "system_panel", "media_control", "notification_open",
        "notification_dismiss", "app_guide", "app_note")

    fun handles(tool: String) = tool in system || tool.startsWith("browser_")

    suspend fun call(service: PhoneAccessibilityService, tool: String, args: JSONObject,
                     unattended: Boolean, virtual: Boolean): JSONObject {
        if (tool == "app_guide" || tool == "app_note") return PhoneExperience.call(service, tool, args)
        if (tool == "device_status") return deviceStatus(service)
        val foreground = tool.startsWith("browser_") || tool in setOf("notification_open", "alarm_set", "alarm_show", "system_panel")
        if (foreground && (virtual || unattended)) return errorResult("main_screen_required")
        return try {
            if (tool.startsWith("browser_")) return PhoneBrowserActivity.call(service, tool, args)
            if (tool == "notification_open" || tool == "notification_dismiss") return PhoneNotifications.call(service, tool, args)
            if (tool == "media_control") return media(service, args)
            if (!confirmPhoneAction(service, service.getString(R.string.extra_confirm), "$tool\n$args")) {
                return errorResult("cancelled")
            }
            requirePhoneUnlocked(service)
            change(service, tool, args)
        } catch (_: SecurityException) {
            errorResult("system_permission_required")
        } catch (_: android.content.ActivityNotFoundException) {
            errorResult("system_panel_unavailable")
        } catch (_: android.hardware.camera2.CameraAccessException) {
            errorResult("camera_busy")
        }
    }

    private fun errorResult(reason: String) = JSONObject().put("error", reason)

    private fun deviceStatus(context: Context): JSONObject {
        val audio = context.getSystemService(AudioManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        val status = JSONObject()
            .put("model", Build.MODEL).put("android", Build.VERSION.RELEASE)
            .put("interactive", power.isInteractive).put("powerSave", power.isPowerSaveMode)
            .put("freeBytes", context.filesDir.usableSpace)
            .put("brightness", Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1))
            .put("ringerMode", audio.ringerMode)
            .put("dndFilter", context.getSystemService(NotificationManager::class.java).currentInterruptionFilter)
        for ((name, stream) in streams) {
            status.put(name, JSONObject().put("volume", audio.getStreamVolume(stream)).put("max", audio.getStreamMaxVolume(stream)))
        }
        return status
    }

    private val streams = mapOf("music" to AudioManager.STREAM_MUSIC, "ring" to AudioManager.STREAM_RING,
        "alarm" to AudioManager.STREAM_ALARM, "notification" to AudioManager.STREAM_NOTIFICATION)

    private fun change(context: Context, tool: String, args: JSONObject): JSONObject {
        val audio = context.getSystemService(AudioManager::class.java)
        fun open(intent: Intent): JSONObject {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return JSONObject().put("opened", true)
        }
        when (tool) {
            "volume_set" -> {
                val stream = requireNotNull(streams[args.getString("stream")])
                val level = args.getInt("level")
                require(level in audio.getStreamMinVolume(stream)..audio.getStreamMaxVolume(stream))
                audio.setStreamVolume(stream, level, 0)
                return JSONObject().put("level", audio.getStreamVolume(stream))
            }
            "brightness_set" -> {
                val value = args.getInt("value")
                require(value in 1..255)
                if (!Settings.System.canWrite(context)) return errorResult("write_settings_required")
                if (!Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, value)) return errorResult("brightness_failed")
                return JSONObject().put("value", Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1))
            }
            "sound_mode" -> {
                audio.ringerMode = when (args.getString("mode")) {
                    "normal" -> AudioManager.RINGER_MODE_NORMAL
                    "silent" -> AudioManager.RINGER_MODE_SILENT
                    "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
                    else -> return errorResult("invalid_arguments")
                }
                return JSONObject().put("ringerMode", audio.ringerMode)
            }
            "dnd_set" -> {
                val manager = context.getSystemService(NotificationManager::class.java)
                if (!manager.isNotificationPolicyAccessGranted) return errorResult("dnd_permission_required")
                manager.setInterruptionFilter(if (args.getBoolean("enabled")) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                    else NotificationManager.INTERRUPTION_FILTER_ALL)
                return JSONObject().put("currentFilter", manager.currentInterruptionFilter)
            }
            "flashlight" -> {
                if (context.checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
                    return errorResult("camera_permission_required")
                val cameras = context.getSystemService(CameraManager::class.java)
                val id = cameras.cameraIdList.firstOrNull {
                    cameras.getCameraCharacteristics(it)[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true
                } ?: return errorResult("no_flashlight")
                cameras.setTorchMode(id, args.getBoolean("enabled"))
            }
            "alarm_show" -> return open(Intent(AlarmClock.ACTION_SHOW_ALARMS))
            "alarm_set" -> {
                val hour = args.getInt("hour")
                val minute = args.getInt("minute")
                require(hour in 0..23 && minute in 0..59)
                return open(Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, hour)
                    .putExtra(AlarmClock.EXTRA_MINUTES, minute).putExtra(AlarmClock.EXTRA_MESSAGE, args.optString("label")))
            }
            "system_panel" -> return open(Intent(when (args.getString("panel")) {
                "wifi" -> Settings.ACTION_WIFI_SETTINGS
                "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
                "network" -> Settings.ACTION_WIRELESS_SETTINGS
                "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
                "display" -> Settings.ACTION_DISPLAY_SETTINGS
                "sound" -> Settings.ACTION_SOUND_SETTINGS
                else -> return errorResult("invalid_arguments")
            }))
            else -> return errorResult("unsupported_tool")
        }
        return JSONObject().put("submitted", true)
    }

    private fun media(context: Context, args: JSONObject): JSONObject {
        val sessions = context.getSystemService(MediaSessionManager::class.java)
            .getActiveSessions(ComponentName(context, PhoneNotifications::class.java))
        val pkg = args.optString("package")
        val player = sessions.firstOrNull { pkg.isBlank() || it.packageName == pkg }
            ?: return errorResult("no_player")
        val controls = player.transportControls
        when (args.getString("action")) {
            "play" -> controls.play()
            "pause" -> controls.pause()
            "next" -> controls.skipToNext()
            "previous" -> controls.skipToPrevious()
            "stop" -> controls.stop()
            "seek" -> controls.seekTo(args.getLong("positionMs").also { require(it >= 0) })
            "status" -> return JSONObject().put("package", player.packageName)
                .put("state", player.playbackState?.state).put("positionMs", player.playbackState?.position)
            else -> return errorResult("invalid_arguments")
        }
        return JSONObject().put("package", player.packageName).put("submitted", true)
    }
}
