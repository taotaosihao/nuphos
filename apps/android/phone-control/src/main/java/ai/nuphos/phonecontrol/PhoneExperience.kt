package ai.nuphos.phonecontrol

import android.content.Context
import androidx.core.content.edit
import org.json.JSONObject

// Keep learned instructions local to one pairing. Store only reviewed notes, never a screen dump.
object PhoneExperience {
    private var guides: JSONObject? = null

    private fun guide(context: Context, app: String): String {
        val index = guides ?: context.assets.open("app-guides/apps.json").bufferedReader().use {
            JSONObject(it.readText()).also { parsed -> guides = parsed }
        }
        return index.optString(app)
    }

    private fun note(context: Context, app: String): String {
        val id = PhoneControlHost.pairedDeviceId(context) ?: return ""
        return notes(context).getString("$id/$app", "").orEmpty()
    }

    private fun notes(context: Context) = context.getSharedPreferences("phone_guides", Context.MODE_PRIVATE)

    fun all(context: Context): Map<String, String> {
        val prefix = (PhoneControlHost.pairedDeviceId(context) ?: return emptyMap()) + "/"
        return notes(context).all.mapNotNull { (key, value) ->
            if (key.startsWith(prefix) && value is String) key.removePrefix(prefix) to value else null
        }.toMap().toSortedMap()
    }

    fun save(context: Context, app: String, note: String) {
        val device = checkNotNull(PhoneControlHost.pairedDeviceId(context)) { "pair_again" }
        require(app.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*")) && note.length <= 4000)
        notes(context).edit {
            if (note.isBlank()) remove("$device/$app") else putString("$device/$app", note.trim())
        }
    }

    internal fun clear(context: Context) = notes(context).edit { clear() }

    internal fun annotate(context: Context, app: String, result: JSONObject): JSONObject {
        val text = listOf(guide(context, app), note(context, app)).filter(String::isNotBlank).joinToString("\n\n")
        if (text.isNotEmpty()) result.put("appGuide", text)
        return result
    }

    internal suspend fun call(service: PhoneAccessibilityService, tool: String, args: JSONObject): JSONObject {
        val app = args.getString("package")
        val old = note(service, app)
        if (tool == "app_guide") return JSONObject().put("package", app).put("note", old).put("guide", guide(service, app))
        val text = args.getString("text").trim()
        val note = if (args.optBoolean("append") && old.isNotBlank()) "$old\n$text" else text
        require(note.length <= 4000)
        val confirmed = confirmPhoneAction(service, service.getString(R.string.extra_save_guide),
            "$app\n\n" + note.ifBlank { service.getString(R.string.extra_remove) })
        if (!confirmed) return JSONObject().put("error", "cancelled")
        if (note(service, app) != old) return JSONObject().put("error", "guide_changed")
        save(service, app, note)
        return JSONObject().put("saved", true)
    }
}
