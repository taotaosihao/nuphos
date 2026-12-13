package ai.nuphos.phonecontrol

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.core.content.edit
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.CharacterCodingException
import java.nio.file.FileAlreadyExistsException
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.ZipException
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val MAX_SEARCH_ENTRIES = 10_000

internal data class PhoneShareSelection(
    private val grant: Uri,
    private val targets: List<PhoneEntry>,
    val uris: List<Uri>,
)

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
    private const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION
    private const val WRITE = Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    private fun prefs(context: Context) = context.getSharedPreferences("phone_file", Context.MODE_PRIVATE)
    private fun document(context: Context) = prefs(context).getString("uri", null)?.let(Uri::parse)
    fun selected(context: Context): PhoneFileAccess? {
        val grant = document(context) ?: return null
        val name = prefs(context).getString("name", null) ?: return null
        return PhoneFileAccess(name, grant.scheme == ContentResolver.SCHEME_FILE || DocumentsContract.isTreeUri(grant))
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
        if (uri.scheme == ContentResolver.SCHEME_FILE) return
        try {
            context.contentResolver.releasePersistableUriPermission(uri, READ or WRITE)
        } catch (_: SecurityException) {
            // The provider already revoked the document.
        }
    }

    fun selectStorage(context: Context, folder: File) {
        clear(context)
        prefs(context).edit {
            putString("uri", Uri.fromFile(folder).toString())
            putString("name", folder.path)
        }
    }

    fun onResult(context: Context, data: Intent): Boolean {
        val uri = data.data ?: return false
        val resolver = context.contentResolver
        try {
            require(uri.scheme == ContentResolver.SCHEME_CONTENT)
            require(DocumentsContract.isTreeUri(uri))
            val root = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
            val label = name(resolver, root)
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

    private fun failure(reason: String) = JSONObject().put("error", reason)

    suspend fun shareDocuments(service: PhoneAccessibilityService, paths: List<String>): PhoneShareSelection =
        withContext(Dispatchers.IO) {
            val scope = scope(service) { coroutineContext.ensureActive() }
            val folder = scope.folder ?: throw IllegalArgumentException("choose_folder_on_phone")
            val entries = paths.map { path ->
                phonePathParts(path)
                folder.resolve(path).also { require(!it.directory) { "is_directory" } }
            }
            val result = PhoneShareSelection(scope.grant, entries, entries.map(folder::document))
            scope.requireCurrent()
            result
        }

    suspend fun call(service: PhoneAccessibilityService, tool: String, args: JSONObject): JSONObject =
        withContext(Dispatchers.IO) {
            var activeScope: PhoneFileScope? = null
            try {
                val current = scope(service) { coroutineContext.ensureActive() }
                activeScope = current
                val result = current.call(tool, args)
                current.requireCurrent()
                result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                failure(when {
                    activeScope?.writing == true -> "result_unknown"
                    e is IllegalStateException && e.message == "Device locked" -> "locked"
                    e is CharacterCodingException -> "invalid_utf8"
                    e is FileAlreadyExistsException -> "file_exists"
                    e is UnsupportedOperationException -> "file_operation_unsupported"
                    e is ZipException -> if (tool == "archive_extract") "invalid_archive" else "invalid_document"
                    (e is IllegalArgumentException || e is IllegalStateException) && e.message in fileErrors -> e.message!!
                    else -> "file_unavailable"
                })
            }
        }

    private fun scope(service: PhoneAccessibilityService, check: () -> Unit): PhoneFileScope {
        val grant = document(service) ?: throw IllegalArgumentException("choose_folder_on_phone")
        val folder = when {
            grant.scheme == ContentResolver.SCHEME_FILE -> StorageFolder(File(requireNotNull(grant.path)))
            grant.scheme == ContentResolver.SCHEME_CONTENT && DocumentsContract.isTreeUri(grant) ->
                PhoneFolder(service.contentResolver, grant)
            grant.scheme == ContentResolver.SCHEME_CONTENT -> null // Existing single-document grants.
            else -> throw IllegalArgumentException("folder_access_required")
        }
        return PhoneFileScope(service, grant, folder, check).also { it.requireCurrent() }
    }

    private val fileErrors = setOf(
        "choose_folder_on_phone", "folder_access_required", "accessibility_off", "locked", "file_read_only",
        "cancelled", "file_changed", "file_exists", "file_too_large", "file_target_mismatch", "file_path_required",
        "is_directory", "invalid_path", "not_directory", "ambiguous_name", "file_not_found", "invalid_arguments",
        "file_name_refused", "file_unavailable", "archive_too_large", "invalid_archive", "archive_duplicate_path",
        "invalid_pdf_pages", "invalid_document", "document_encrypted", "document_unsupported", "document_too_large",
        "document_text_too_large", "result_unknown",
    )

    private class PhoneFileScope(
        private val service: PhoneAccessibilityService,
        val grant: Uri,
        val folder: FolderAccess?,
        private val check: () -> Unit,
    ) {
        var writing = false
            private set
        private val resolver = service.contentResolver

        fun requireCurrent(writable: Boolean = false) {
            check()
            require(PhoneAccessibilityService.connected === service) { "accessibility_off" }
            requirePhoneUnlocked(service)
            require(grant == document(service)) { "file_changed" }
            if (folder is StorageFolder) {
                require(PhoneStorage.available(service, File(requireNotNull(grant.path)))) { "folder_access_required" }
            } else {
                val permission = resolver.persistedUriPermissions.find { it.uri == grant && it.isReadPermission }
                require(permission != null) { "folder_access_required" }
                require(!writable || permission.isWritePermission) { "file_read_only" }
            }
        }

        private fun grantedFolder(): FolderAccess = folder ?: throw IllegalArgumentException("choose_folder_on_phone")

        suspend fun call(tool: String, args: JSONObject): JSONObject = when (tool) {
            "file_list" -> list(args)
            "file_search" -> search(args)
            "file_stat" -> stat(args)
            "file_read" -> read(args, binary = false)
            "file_read_binary" -> read(args, binary = true)
            "file_write" -> writeText(args)
            "file_write_binary" -> writeBinary(args)
            "file_mkdir" -> mkdir(args)
            "file_move" -> move(args)
            "file_delete" -> delete(args)
            "archive_create" -> archiveCreate(args)
            "archive_extract" -> archiveExtract(args)
            else -> throw IllegalArgumentException("invalid_arguments")
        }

        private fun list(args: JSONObject): JSONObject {
            val directory = grantedFolder().resolve(args.path().orEmpty())
            require(directory.directory) { "not_directory" }
            val offset = args.integer("offset", 0, 0..Int.MAX_VALUE)
            val (page, next) = phonePage(offset) { visit -> grantedFolder().children(directory.id) { check(); visit(it) } }
            val entries = JSONArray()
            for (entry in page) entries.put(JSONObject().put("name", entry.name).put("directory", entry.directory))
            return JSONObject().put("entries", entries).put("nextOffset", next)
        }

        private fun search(args: JSONObject): JSONObject {
            val folder = grantedFolder()
            val path = args.path().orEmpty()
            val root = folder.resolve(path)
            require(root.directory) { "not_directory" }
            val query = args.string("query")
            require(query != null && query.isNotBlank() && query.length <= 256) { "invalid_arguments" }
            val offset = args.integer("offset", 0, 0..MAX_SEARCH_ENTRIES)
            val entries = JSONArray()
            val visited = HashSet<String>()
            var scanned = 0
            var matches = 0
            var more = false
            var truncated = false
            fun scan(directory: PhoneEntry, base: String) {
                if (more) return
                if (!visited.add(directory.id)) return
                val children = mutableListOf<PhoneEntry>()
                folder.children(directory.id) { entry ->
                    check()
                    if (scanned == MAX_SEARCH_ENTRIES) {
                        truncated = true
                        false
                    } else {
                        scanned++
                        children.add(entry)
                        true
                    }
                }
                for (entry in children.sortedBy { it.name }) {
                    val relative = if (base.isEmpty()) entry.name else "$base/${entry.name}"
                    if (relative.length > 1024 || relative.count { it == '/' } >= 32) {
                        truncated = true
                        continue
                    }
                    if (entry.name.contains(query, ignoreCase = true) && matches++ >= offset) {
                        if (entries.length() == 50) { more = true; return }
                        entries.put(JSONObject().put("path", relative).put("name", entry.name).put("directory", entry.directory))
                    }
                    if (entry.directory && scanned < MAX_SEARCH_ENTRIES) scan(entry, relative)
                    else if (entry.directory) truncated = true
                    if (more) return
                }
            }
            scan(root, path)
            return JSONObject().put("entries", entries)
                .put("nextOffset", if (more) offset + entries.length() else null)
                .apply { if (truncated) put("truncated", true) }
        }

        private fun stat(args: JSONObject): JSONObject {
            val path = args.path().orEmpty()
            val entry = grantedFolder().resolve(path)
            val mime = entry.mimeType ?: if (entry.directory) DocumentsContract.Document.MIME_TYPE_DIR else phoneMimeType(entry.name)
            return JSONObject().put("name", entry.name).put("path", path).put("directory", entry.directory)
                .put("mimeType", mime).put("bytes", entry.size).put("modifiedMillis", entry.modifiedMillis)
        }

        private data class Target(val name: String, val entry: PhoneEntry?)

        private fun target(path: String?, allowLegacyDefault: Boolean = false): Target {
            if (folder == null) {
                val current = name(resolver, grant)
                require(path == current || (path == null && allowLegacyDefault)) { "file_target_mismatch" }
                return Target(current, null)
            }
            require(!path.isNullOrEmpty()) { "file_path_required" }
            val entry = folder.resolve(path)
            require(!entry.directory) { "is_directory" }
            return Target(path, entry)
        }

        private fun input(file: Target): InputStream =
            file.entry?.let { grantedFolder().input(it) } ?: resolver.openInputStream(grant) ?: throw IOException()

        private fun output(file: Target): OutputStream =
            file.entry?.let { grantedFolder().output(it) } ?: resolver.openOutputStream(grant, "wt") ?: throw IOException()

        private fun read(args: JSONObject, binary: Boolean): JSONObject {
            val file = target(args.path(), allowLegacyDefault = !binary)
            val offset = args.integer("offset", 0, 0..MAX_FILE_OFFSET)
            val result = JSONObject().put("name", file.name)
            if (binary) {
                val limit = args.integer("limit", MAX_BINARY_PAGE_BYTES, 1..MAX_BINARY_PAGE_BYTES)
                val (bytes, next) = input(file).use { readPhoneBinaryPage(it, offset, limit, check) }
                return result.put("encoding", "base64").put("base64", Base64.getEncoder().encodeToString(bytes))
                    .put("bytes", bytes.size).withNext(next)
            }
            val limit = args.integer("limit", MAX_FILE_BYTES, 4..MAX_FILE_BYTES)
            val pages = args.string("pages")
            val format = phoneDocumentFormat(file.name, file.entry?.mimeType)
            require(format != null || pages == null) { "invalid_arguments" }
            val page = if (format == null) input(file).use { readPhoneTextPage(it, offset, limit, check) } else {
                require((file.entry?.size ?: 0L) <= MAX_FILE_OFFSET) { "file_too_large" }
                val extracted = extractPhoneDocument(service, format, pages, { input(file) }, check)
                result.put("format", format).put("pageCount", extracted.pageCount)
                    .put("firstPage", extracted.firstPage).put("lastPage", extracted.lastPage)
                if (extracted.lastPage != null && extracted.lastPage < requireNotNull(extracted.pageCount)) {
                    result.put("nextPage", extracted.lastPage + 1)
                }
                readPhoneTextPage(extracted.text.byteInputStream(), offset, limit, check)
            }
            return result.put("text", page.data).withNext(page.nextOffset)
        }

        private suspend fun approve(title: Int, details: String) {
            requireCurrent(writable = true)
            require(confirmPhoneAction(service, service.getString(title), details)) { "cancelled" }
            requireCurrent(writable = true)
        }

        private fun displayPath(path: String): String = service.getString(
            R.string.file_action_path, prefs(service).getString("name", null).orEmpty(), path,
        )

        private fun writable(entry: PhoneEntry?) {
            if (folder is StorageFolder) require(entry != null && File(entry.id).canWrite()) { "file_read_only" }
        }

        private suspend fun writeText(args: JSONObject): JSONObject {
            val text = args.string("text") ?: throw IllegalArgumentException("invalid_arguments")
            val bytes = text.encodeToByteArray(throwOnInvalidSequence = true)
            require(bytes.size <= MAX_FILE_BYTES) { "file_too_large" }
            val create = args.opt("create")
            require(create == null || create is Boolean) { "invalid_arguments" }
            if (create == true) {
                val dest = destination(args.requiredPath())
                approve(R.string.file_create_title, service.getString(
                    R.string.file_create_details, displayPath(dest.path), bytes.size, text,
                ))
                return createBytes(dest, bytes)
            }
            val file = target(args.path())
            writable(file.entry)
            requireCurrent(writable = true)
            val original = input(file).use(::readPhoneText)
            val details = service.getString(R.string.file_replace_details, displayPath(file.name),
                original.toByteArray().size, bytes.size, text)
            val error = replacePhoneText(
                original, text,
                confirm = { confirmPhoneAction(service, service.getString(R.string.file_replace_title), details) },
                current = {
                    requireCurrent(writable = true)
                    val same = if (file.entry == null) name(resolver, grant) == file.name
                    else file.entry.sameTarget(existing(file.name))
                    if (same) input(file).use(::readPhoneText) else null
                },
            ) {
                requireCurrent(writable = true)
                writing = true
                output(file).use { it.write(bytes) }
            }
            if (error != null) return failure(error)
            return fileResult(file.name, bytes.size)
        }

        private suspend fun writeBinary(args: JSONObject): JSONObject {
            val base64 = args.string("base64") ?: throw IllegalArgumentException("invalid_arguments")
            require(base64.length <= MAX_FILE_BYTES) { "file_too_large" }
            val bytes = try {
                Base64.getDecoder().decode(base64)
            } catch (_: IllegalArgumentException) {
                throw IllegalArgumentException("invalid_arguments")
            }
            require(bytes.size <= MAX_BINARY_PAGE_BYTES) { "file_too_large" }
            require(Base64.getEncoder().encodeToString(bytes) == base64) { "invalid_arguments" }
            val dest = destination(args.requiredPath())
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            approve(R.string.file_create_title, service.getString(
                R.string.file_binary_details, displayPath(dest.path), bytes.size, hash,
            ))
            return createBytes(dest, bytes)
        }

        private data class Destination(val path: String, val parentPath: String, val parent: PhoneEntry, val name: String)

        private fun destination(path: String): Destination {
            val names = phonePathParts(path)
            val folder = grantedFolder()
            val parentPath = names.dropLast(1).joinToString("/")
            val parent = folder.resolve(parentPath)
            require(folder.child(parent, names.last()) == null) { "file_exists" }
            writable(parent)
            return Destination(path, parentPath, parent, names.last())
        }

        private fun checkDestination(dest: Destination) {
            require(dest.parent.sameTarget(existing(dest.parentPath))) { "file_changed" }
            require(grantedFolder().child(dest.parent, dest.name) == null) { "file_exists" }
        }

        private fun existing(path: String): PhoneEntry? = try {
            grantedFolder().resolve(path)
        } catch (e: IllegalArgumentException) {
            if (e.message == "file_not_found") null else throw e
        }

        private fun beginWriting() {
            requireCurrent(writable = true)
            writing = true
        }

        private fun <T> createEntries(block: (PhoneFileCreation) -> T): T {
            val creation = PhoneFileCreation(grantedFolder(), ::beginWriting)
            try {
                return block(creation)
            } catch (e: Exception) {
                creation.rollBack()
                throw e
            }
        }

        private fun createBytes(dest: Destination, bytes: ByteArray): JSONObject = createEntries { creation ->
            checkDestination(dest)
            val file = creation.create(dest.parent, dest.name, directory = false)
            val folder = grantedFolder()
            folder.output(file).use { it.write(bytes) }
            val readBack = folder.input(file).use { it.readNBytes(bytes.size + 1) }
            require(file.sameTarget(existing(dest.path)) && readBack.contentEquals(bytes)) { "result_unknown" }
            fileResult(dest.path, bytes.size)
        }

        private suspend fun mkdir(args: JSONObject): JSONObject {
            val dest = destination(args.requiredPath())
            approve(R.string.file_mkdir_title, displayPath(dest.path))
            return createEntries { creation ->
                checkDestination(dest)
                val added = creation.create(dest.parent, dest.name, directory = true)
                require(added.sameTarget(existing(dest.path))) { "result_unknown" }
                JSONObject().put("path", dest.path).put("directory", true).put("verified", true)
            }
        }

        private suspend fun move(args: JSONObject): JSONObject {
            val path = args.requiredPath()
            val folder = grantedFolder()
            val source = folder.resolve(path)
            val parent = folder.resolve(path.substringBeforeLast('/', ""))
            val dest = destination(args.requiredPath("dest"))
            require(!source.directory || !dest.path.startsWith("$path/")) { "invalid_path" }
            writable(parent)
            approve(R.string.file_move_title, service.getString(
                R.string.file_move_details, displayPath(path), displayPath(dest.path),
            ))
            require(source == existing(path) && parent.sameTarget(existing(path.substringBeforeLast('/', "")))) { "file_changed" }
            checkDestination(dest)
            beginWriting()
            folder.move(source, parent, dest.parent, dest.name)
            val moved = existing(dest.path)
            require(moved != null && moved.directory == source.directory && existing(path) == null &&
                (source.fileKey == null || source.fileKey == moved.fileKey)) { "result_unknown" }
            return JSONObject().put("path", path).put("dest", dest.path).put("verified", true)
        }

        private suspend fun delete(args: JSONObject): JSONObject {
            val path = args.requiredPath()
            val folder = grantedFolder()
            val entry = folder.resolve(path)
            val parentPath = path.substringBeforeLast('/', "")
            val parent = folder.resolve(parentPath)
            writable(parent)
            val details = if (entry.directory) service.getString(R.string.file_delete_folder_details, displayPath(path))
                else displayPath(path)
            approve(R.string.file_delete_title, details)
            require(entry == existing(path) && parent.sameTarget(existing(parentPath))) { "file_changed" }
            beginWriting()
            folder.delete(entry, recursive = true, check = check)
            require(existing(path) == null) { "result_unknown" }
            return JSONObject().put("path", path).put("verified", true)
        }

        private suspend fun archiveCreate(args: JSONObject): JSONObject {
            val folder = grantedFolder()
            val argsPaths = args.optJSONArray("paths") ?: throw IllegalArgumentException("invalid_arguments")
            require(argsPaths.length() in 1..32) { "invalid_arguments" }
            val paths = (0 until argsPaths.length()).map { index ->
                val path = argsPaths.opt(index) as? String ?: throw IllegalArgumentException("invalid_path")
                phonePathParts(path)
                path to folder.resolve(path)
            }
            require(paths.map { it.first }.toSet().size == paths.size) { "invalid_arguments" }
            val dest = destination(args.requiredPath("output"))
            require(dest.name.endsWith(".zip", ignoreCase = true)) { "invalid_arguments" }
            approve(R.string.file_zip_create_title, service.getString(
                R.string.file_zip_create_details, displayPath(dest.path), paths.joinToString("\n") { displayPath(it.first) },
            ))
            require(paths.all { (path, entry) -> existing(path) == entry }) { "file_changed" }
            return temporaryZip { temporary ->
                zipPhoneFiles(folder, paths, temporary, check)
                createEntries { creation ->
                    checkDestination(dest)
                    val target = creation.create(dest.parent, dest.name, directory = false)
                    temporary.inputStream().use { input -> folder.output(target).use { output ->
                        copyPhoneBytes(input, output, MAX_ARCHIVE_BYTES, "archive_too_large", check)
                    } }
                    val written = existing(dest.path)
                    require(target.sameTarget(written) && (written?.size == null || written.size == temporary.length())) { "result_unknown" }
                    JSONObject().put("output", dest.path).put("bytes", temporary.length())
                }
            }
        }

        private suspend fun archiveExtract(args: JSONObject): JSONObject {
            val folder = grantedFolder()
            val archive = args.requiredPath("archive")
            val source = target(archive)
            require((source.entry?.size ?: 0L) <= MAX_ARCHIVE_BYTES) { "archive_too_large" }
            val dest = destination(args.requiredPath("dest"))
            approve(R.string.file_zip_extract_title, service.getString(
                R.string.file_zip_extract_details, displayPath(archive), displayPath(dest.path),
            ))
            require(existing(archive) == source.entry) { "file_changed" }
            return temporaryZip { temporary ->
                input(source).use { input -> temporary.outputStream().use { output ->
                    copyPhoneBytes(input, output, MAX_ARCHIVE_BYTES, "archive_too_large", check)
                } }
                ZipFile(temporary).use { zip ->
                    val layout = phoneZipLayout(zip)
                    for (relative in layout.keys) phonePathParts("${dest.path}/$relative")
                    createEntries { creation ->
                        checkDestination(dest)
                        val root = creation.create(dest.parent, dest.name, directory = true)
                        val bytes = unzipPhoneFiles(zip, layout, folder, creation, root, check)
                        require(root.sameTarget(existing(dest.path))) { "result_unknown" }
                        JSONObject().put("dest", dest.path).put("entries", layout.size).put("bytes", bytes)
                    }
                }
            }
        }

        private fun temporaryZip(block: (File) -> JSONObject): JSONObject {
            val temporary = File.createTempFile("phone-archive-", ".zip", service.cacheDir)
            try {
                return block(temporary)
            } finally {
                temporary.delete()
            }
        }
    }
}

private fun JSONObject.string(key: String): String? {
    val value = opt(key) ?: return null
    return value as? String ?: throw IllegalArgumentException("invalid_arguments")
}

private fun JSONObject.path(key: String = "path"): String? {
    val value = opt(key) ?: if (key == "path") opt("name") else null
    if (value == null) return null
    return value as? String ?: throw IllegalArgumentException("invalid_path")
}

private fun JSONObject.requiredPath(key: String = "path"): String {
    val value = path(key) ?: throw IllegalArgumentException("file_path_required")
    phonePathParts(value)
    return value
}

private fun JSONObject.integer(key: String, default: Int, range: IntRange): Int {
    val value = opt(key) ?: return default
    require(value is Number && value.toInt() in range && value.toInt().toDouble() == value.toDouble()) { "invalid_arguments" }
    return value.toInt()
}

private fun JSONObject.withNext(next: Int?): JSONObject {
    if (next != null) {
        if (next <= MAX_FILE_OFFSET) put("nextOffset", next) else put("truncated", true)
    }
    return this
}

private fun fileResult(path: String, bytes: Int) = JSONObject().put("name", path).put("bytes", bytes).put("verified", true)
