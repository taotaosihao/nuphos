package ai.nuphos.phonecontrol

import android.app.Activity
import android.app.KeyguardManager
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.core.content.edit
import java.io.IOException
import java.io.InputStream
import java.nio.charset.CharacterCodingException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal const val MAX_FILE_BYTES = 64 * 1024

internal fun readPhoneText(input: InputStream): String {
    // A document provider can expose a pipe with no known length.
    val bytes = ByteArray(MAX_FILE_BYTES + 1)
    var count = 0
    while (count < bytes.size) {
        val n = input.read(bytes, count, bytes.size - count)
        if (n < 0) break
        count += n
    }
    require(count <= MAX_FILE_BYTES) { "file_too_large" }
    return bytes.decodeToString(0, count, throwOnInvalidSequence = true)
}

internal suspend fun replacePhoneText(
    original: String,
    expected: String,
    confirm: suspend () -> Boolean,
    current: () -> String?,
    write: () -> Unit,
): String? {
    if (!confirm()) return "cancelled"
    if (current() != original) return "file_changed"
    write()
    return if (current() == expected) null else "result_unknown"
}

internal object PhoneFiles {
    const val REQUEST_CODE = 102
    private const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION
    private const val WRITE = Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    private fun prefs(context: Context) = context.getSharedPreferences("phone_file", Context.MODE_PRIVATE)
    private fun document(context: Context) = prefs(context).getString("uri", null)?.let(Uri::parse)
    fun selected(context: Context): String? = prefs(context).getString("name", null)

    fun choose(activity: Activity) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/*"
            addFlags(READ or WRITE or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        activity.startActivityForResult(intent, REQUEST_CODE)
    }

    private fun name(resolver: ContentResolver, uri: Uri): String {
        val columns = arrayOf(OpenableColumns.DISPLAY_NAME)
        return resolver.query(uri, columns, null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }?.takeIf { it.isNotBlank() } ?: throw IOException()
    }

    fun clear(context: Context) {
        val uri = document(context) ?: return
        prefs(context).edit { clear() }
        try {
            context.contentResolver.releasePersistableUriPermission(uri, READ or WRITE)
        } catch (_: SecurityException) {
            // The provider already revoked the document.
        }
    }

    fun onResult(context: Context, data: Intent): Boolean {
        val uri = data.data ?: return false
        val resolver = context.contentResolver
        try {
            require(uri.scheme == ContentResolver.SCHEME_CONTENT)
            val label = name(resolver, uri)
            require(data.flags and READ != 0)
            if (data.flags and WRITE != 0) {
                resolver.takePersistableUriPermission(uri, READ or WRITE)
            } else {
                resolver.takePersistableUriPermission(uri, READ)
            }
            if (uri != document(context)) clear(context)
            prefs(context).edit {
                putString("uri", uri.toString())
                putString("name", label)
            }
            return true
        } catch (_: Exception) {
            Toast.makeText(context, R.string.file_unavailable, Toast.LENGTH_LONG).show()
            return false
        }
    }

    private fun read(resolver: ContentResolver, uri: Uri): String =
        resolver.openInputStream(uri)?.use(::readPhoneText) ?: throw IOException()

    private fun failure(reason: String) = JSONObject().put("error", reason)

    suspend fun call(service: PhoneAccessibilityService, tool: String, args: JSONObject): JSONObject {
        val uri = document(service) ?: return failure("choose_file_on_phone")
        val resolver = service.contentResolver
        var writing = false
        try {
            val (label, original) = withContext(Dispatchers.IO) { name(resolver, uri) to read(resolver, uri) }
            if (tool == "file_read") return JSONObject().put("name", label).put("text", original)
            if (tool != "file_write" || args.opt("name") != label) return failure("file_target_mismatch")
            val text = args.opt("text") as? String ?: return failure("invalid_arguments")
            val bytes = text.encodeToByteArray(throwOnInvalidSequence = true)
            if (bytes.size > MAX_FILE_BYTES) return failure("file_too_large")
            if (resolver.persistedUriPermissions.none { it.uri == uri && it.isWritePermission }) {
                return failure("file_read_only")
            }
            val details = service.getString(
                R.string.file_replace_details, label, original.toByteArray().size, bytes.size, text
            )
            return withContext(Dispatchers.IO) {
                val error = replacePhoneText(
                    original, text,
                    confirm = { confirmPhoneAction(service, service.getString(R.string.file_replace_title), details) },
                    current = {
                        if (uri == document(service) && name(resolver, uri) == label) read(resolver, uri) else null
                    },
                ) {
                    ensureActive()
                    if (PhoneAccessibilityService.connected !== service ||
                        service.getSystemService(KeyguardManager::class.java).isKeyguardLocked
                    ) throw SecurityException()
                    // Opening with truncation can already modify the document.
                    writing = true
                    val output = resolver.openOutputStream(uri, "wt") ?: throw IOException()
                    output.use { it.write(bytes) }
                }
                if (error != null) return@withContext failure(error)
                JSONObject().put("name", label).put("bytes", bytes.size).put("verified", true)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            return failure(when {
                writing -> "result_unknown"
                e is CharacterCodingException -> "invalid_utf8"
                e is IllegalArgumentException && e.message == "file_too_large" -> "file_too_large"
                else -> "file_unavailable"
            })
        }
    }
}
