package ai.nuphos.phonecontrol

import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal object PhoneApps {
    private const val PAGE_SIZE = 50
    private const val MAX_SHARE_BYTES = 32L * 1024 * 1024
    private const val SHARE_LIFETIME_MS = 24 * 60 * 60 * 1000L
    private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)*")
    private val blockedSchemes = setOf("file", "content", "intent", "javascript", "data", "blob", "about",
        "android-app", "android.resource")
    private val composeSchemes = setOf("mailto", "sms", "smsto", "mms", "mmsto")
    private val publicSettings = setOf(
        Settings.ACTION_SETTINGS, Settings.ACTION_WIFI_SETTINGS, Settings.ACTION_BLUETOOTH_SETTINGS,
        Settings.ACTION_SOUND_SETTINGS, Settings.ACTION_DISPLAY_SETTINGS, Settings.ACTION_APP_NOTIFICATION_SETTINGS,
    )

    fun list(context: Context, args: JSONObject): JSONObject {
        val query = string(args, "query")?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val includeSystem = flag(args, "includeSystem")
        val offset = args.opt("offset")?.let { it as? Int ?: error("invalid_arguments") } ?: 0
        require(offset >= 0)
        val pm = context.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.applicationInfo }.distinctBy { it.packageName }
            .filter { includeSystem || query.isNotEmpty() || !systemApp(it) }
            .map { pm.getApplicationLabel(it).toString() to it }
            .filter { (label, app) -> label.lowercase(Locale.ROOT).contains(query) || app.packageName.lowercase(Locale.ROOT).contains(query) }
            .sortedWith(compareBy({ it.first.lowercase(Locale.ROOT) }, { it.second.packageName }))
        val entries = JSONArray()
        apps.drop(offset).take(PAGE_SIZE).forEach { (label, app) ->
            entries.put(JSONObject().put("label", label).put("package", app.packageName).put("system", systemApp(app)))
        }
        return JSONObject().put("entries", entries).apply {
            if (apps.size - offset > PAGE_SIZE) put("nextOffset", offset + PAGE_SIZE)
        }
    }

    fun info(context: Context, args: JSONObject): JSONObject {
        val target = checkNotNull(targetPackage(args)) { "invalid_arguments" }
        val pm = context.packageManager
        val info = try {
            pm.getPackageInfo(target, PackageManager.PackageInfoFlags.of(PackageManager.GET_ACTIVITIES.toLong()))
        } catch (_: PackageManager.NameNotFoundException) {
            return JSONObject().put("error", "app_not_found")
        }
        val app = checkNotNull(info.applicationInfo) { "app_not_found" }
        val activities = info.activities.orEmpty().filter { it.exported && it.enabled &&
            (it.permission == null || context.checkSelfPermission(it.permission) == PackageManager.PERMISSION_GRANTED)
        }.map { it.name }.sorted()
        return JSONObject().put("label", pm.getApplicationLabel(app).toString()).put("package", target)
            .put("version", info.versionName ?: JSONObject.NULL).put("versionCode", info.longVersionCode)
            .put("system", systemApp(app)).put("firstInstallTime", info.firstInstallTime)
            .put("lastUpdateTime", info.lastUpdateTime).put("activities", JSONArray(activities.take(50)))
    }

    fun publicIntent(tool: String, args: JSONObject): Intent {
        val target = targetPackage(args)
        val link = tool == "app_open_link"
        val rawUri = string(args, if (link) "uri" else "data")
        val data = rawUri?.let { publicUri(it, target) }
        val type = if (link) null else string(args, "type")?.also {
            require(it.length <= 127 && it.matches(Regex("(?:[A-Za-z0-9!#$&^_.+*-]+)/[A-Za-z0-9!#$&^_.+*-]+")))
        }
        val action = if (link) {
            checkNotNull(data) { "invalid_arguments" }
            when (data.scheme) {
                "tel" -> Intent.ACTION_DIAL
                in composeSchemes -> Intent.ACTION_SENDTO
                else -> Intent.ACTION_VIEW
            }
        } else checkNotNull(string(args, "action")) { "invalid_arguments" }

        when (action) {
            Intent.ACTION_VIEW -> check(data != null && data.scheme != "tel" && data.scheme !in composeSchemes) { "intent_data_unsupported" }
            Intent.ACTION_DIAL -> check(data?.scheme == "tel" && type == null) { "intent_data_unsupported" }
            Intent.ACTION_SENDTO -> check(data?.scheme in composeSchemes && type == null) { "intent_data_unsupported" }
            Intent.ACTION_SEARCH -> check(target != null && data == null && type == null) { "intent_data_unsupported" }
            in publicSettings -> check(data == null && type == null) { "intent_data_unsupported" }
            else -> error("intent_action_unsupported")
        }

        return Intent(action).apply {
            setPackage(target)
            setDataAndType(data, type)
            if (action == Intent.ACTION_VIEW) addCategory(Intent.CATEGORY_BROWSABLE)
            if (link) return@apply
            val extras = args.opt("extras")?.let { it as? JSONObject ?: error("invalid_arguments") } ?: return@apply
            check((target != null || action in publicSettings) && extras.length() <= 16) { "intent_extras_unsupported" }
            for (key in extras.keys()) {
                require(key.length in 1..120 && key.none { it.isISOControl() })
                when (val value = extras.get(key)) {
                    is String -> {
                        require(value.length <= 4000)
                        putExtra(key, value)
                    }
                    is Int -> putExtra(key, value)
                    is Long -> putExtra(key, value)
                    is Double -> {
                        require(value.isFinite())
                        putExtra(key, value)
                    }
                    is Boolean -> putExtra(key, value)
                    else -> error("intent_extras_unsupported")
                }
            }
        }
    }

    private fun publicUri(value: String, target: String?): Uri {
        require(value.length in 1..4096 && value.none { it.isWhitespace() || it.isISOControl() || it == '\\' })
        val uri = Uri.parse(value).normalizeScheme()
        val scheme = checkNotNull(uri.scheme) { "intent_uri_unsupported" }
        check(scheme !in blockedSchemes) { "intent_uri_unsupported" }
        when (scheme) {
            "http", "https" -> check(!uri.host.isNullOrEmpty() && uri.userInfo == null) { "intent_uri_unsupported" }
            "tel" -> check(uri.fragment == null && uri.schemeSpecificPart?.matches(Regex("[+0-9(). -]{1,80}")) == true) {
                "intent_uri_unsupported"
            }
            "geo", in composeSchemes -> Unit
            else -> check(target != null && scheme.matches(Regex("[a-z][a-z0-9+.-]{0,63}"))) { "intent_uri_requires_package" }
        }
        return uri
    }

    data class Share(val intent: Intent, val temporary: File?) {
        suspend fun discard() {
            if (temporary != null) withContext(NonCancellable + Dispatchers.IO) { temporary.deleteRecursively() }
        }
    }

    suspend fun share(service: PhoneAccessibilityService, args: JSONObject): Share? {
        val text = string(args, "text")
        val target = targetPackage(args)
        val inputs = args.opt("paths")?.let { it as? JSONArray ?: error("invalid_arguments") }
        require((inputs?.length() ?: 0) <= 10 && (text == null || text.length <= 4000))
        val paths = List(inputs?.length() ?: 0) { index ->
            (inputs?.get(index) as? String)?.also { phonePathParts(it) } ?: error("invalid_arguments")
        }
        require(paths.isNotEmpty() || !text.isNullOrBlank())
        val selection = if (paths.isEmpty()) null else shareDocuments(service, paths)
        val summary = service.getString(R.string.phone_share_details,
            target ?: service.getString(R.string.phone_share_system_picker), paths.joinToString("\n"), text.orEmpty())
        if (!confirmPhoneAction(service, service.getString(R.string.phone_share_title), summary)) return null
        if (selection != null) check(shareDocuments(service, paths) == selection) { "file_changed" }
        val share = prepareShare(service, selection?.uris.orEmpty(), target, text)
        try {
            if (share.temporary != null) check(shareDocuments(service, paths) == selection) { "file_changed" }
            return share
        } catch (error: Exception) {
            share.discard()
            throw error
        }
    }

    private suspend fun shareDocuments(service: PhoneAccessibilityService, paths: List<String>) = try {
        PhoneFiles.shareDocuments(service, paths)
    } catch (error: IllegalArgumentException) {
        throw IllegalStateException(error.message ?: "file_not_found", error)
    } catch (error: IOException) {
        throw IllegalStateException("file_unavailable", error)
    }

    private suspend fun prepareShare(context: Context, documents: List<Uri>, target: String?, text: String?): Share {
        var directory: File? = null
        try {
            return withContext(Dispatchers.IO) {
                var remaining = MAX_SHARE_BYTES
                val shared = ArrayList(documents.mapIndexed { index, uri ->
                    ensureActive()
                    if (uri.scheme == ContentResolver.SCHEME_CONTENT) return@mapIndexed uri
                    check(uri.scheme == ContentResolver.SCHEME_FILE) { "file_not_shareable" }
                    val source = File(checkNotNull(uri.path))
                    val folder = directory ?: shareFolder(context).also { directory = it }
                    val subfolder = File(folder, index.toString()).also { check(it.mkdir()) { "share_unavailable" } }
                    val destination = File(subfolder, source.name)
                    Files.newInputStream(source.toPath(), LinkOption.NOFOLLOW_LINKS).use { input ->
                        destination.outputStream().use { output ->
                            val buffer = ByteArray(8192)
                            while (true) {
                                ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                remaining -= count
                                check(remaining >= 0) { "share_files_too_large" }
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    FileProvider.getUriForFile(context, "${context.packageName}.phone-share", destination)
                })
                val types = shared.map { context.contentResolver.getType(it) ?: "application/octet-stream" }.distinct()
                val intent = Intent(if (shared.size > 1) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND).apply {
                    type = when {
                        types.isEmpty() -> "text/plain"
                        types.size == 1 -> types.first()
                        types.map { it.substringBefore('/') }.distinct().size == 1 -> types.first().substringBefore('/') + "/*"
                        else -> "*/*"
                    }
                    if (text != null) putExtra(Intent.EXTRA_TEXT, text)
                    if (shared.isNotEmpty()) {
                        if (shared.size == 1) putExtra(Intent.EXTRA_STREAM, shared.single())
                        else putParcelableArrayListExtra(Intent.EXTRA_STREAM, shared)
                        clipData = ClipData("Nuphos", arrayOf(type ?: "application/octet-stream"), ClipData.Item(shared.first())).apply {
                            shared.drop(1).forEach { addItem(ClipData.Item(it)) }
                        }
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
                Share(if (target == null) Intent.createChooser(intent, null) else intent.setPackage(target), directory)
            }
        } catch (error: Exception) {
            withContext(NonCancellable + Dispatchers.IO) { directory?.deleteRecursively() }
            if (error is IOException) throw IllegalStateException("share_unavailable", error)
            throw error
        }
    }

    private fun shareFolder(context: Context): File {
        val root = File(context.cacheDir, "phone-share").also { check(it.isDirectory || it.mkdir()) { "share_unavailable" } }
        val cutoff = System.currentTimeMillis() - SHARE_LIFETIME_MS
        root.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.deleteRecursively() }
        return Files.createTempDirectory(root.toPath(), "outgoing-").toFile()
    }

    private fun targetPackage(args: JSONObject) = string(args, "package")?.also {
        require(it.length <= 255 && it.matches(packagePattern))
    }

    private fun string(args: JSONObject, key: String): String? = args.opt(key)?.let { it as? String ?: error("invalid_arguments") }
    private fun flag(args: JSONObject, key: String): Boolean = args.opt(key)?.let { it as? Boolean ?: error("invalid_arguments") } ?: false
    private fun systemApp(app: ApplicationInfo) = app.flags and ApplicationInfo.FLAG_SYSTEM != 0
}
