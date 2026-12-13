package ai.nuphos.phonecontrol

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes

internal data class PhoneEntry(
    val id: String,
    val name: String,
    val directory: Boolean,
    val size: Long? = null,
    val modifiedMillis: Long? = null,
    val mimeType: String? = null,
    val fileKey: Any? = null,
) {
    fun sameTarget(other: PhoneEntry?): Boolean =
        other != null && id == other.id && directory == other.directory && fileKey == other.fileKey
}

internal fun phoneMimeType(name: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
        ?: "application/octet-stream"

internal fun validPhoneName(name: String): Boolean =
    name.isNotBlank() && name != "." && name != ".." &&
        name.none { it == '/' || it == '\\' || it.code < 32 }

internal fun phonePathParts(path: String): List<String> {
    val parts = path.split('/')
    require(path.length <= 1024 && parts.size <= 32 && parts.all(::validPhoneName)) { "invalid_path" }
    return parts
}

// Document IDs are opaque. Only the provider can translate a path component to a child ID.
internal fun resolvePhoneEntry(
    root: PhoneEntry,
    path: String,
    children: (String, (PhoneEntry) -> Boolean) -> Unit,
): PhoneEntry {
    if (path.isEmpty()) return root
    return phonePathParts(path).fold(root) { parent, part ->
        requireNotNull(phoneChild(parent, part, children)) { "file_not_found" }
    }
}

private fun phoneChild(
    parent: PhoneEntry, name: String, children: (String, (PhoneEntry) -> Boolean) -> Unit,
): PhoneEntry? {
    require(parent.directory) { "not_directory" }
    require(validPhoneName(name)) { "invalid_path" }
    var found: PhoneEntry? = null
    children(parent.id) { entry ->
        if (entry.name == name) {
            require(found == null) { "ambiguous_name" }
            found = entry
        }
        true
    }
    return found
}

internal fun phonePage(
    offset: Int,
    children: ((PhoneEntry) -> Boolean) -> Unit,
): Pair<List<PhoneEntry>, Int?> {
    val page = mutableListOf<PhoneEntry>()
    var index = 0
    var next: Int? = null
    children { entry ->
        if (index++ < offset) return@children true
        if (page.size == 50) {
            next = offset + page.size
            return@children false
        }
        page.add(entry)
        true
    }
    return page to next
}

internal interface FolderAccess {
    fun resolve(path: String): PhoneEntry
    fun document(entry: PhoneEntry): Uri
    fun child(parent: PhoneEntry, name: String): PhoneEntry?
    fun children(parent: String, visit: (PhoneEntry) -> Boolean)
    fun input(entry: PhoneEntry): InputStream
    fun output(entry: PhoneEntry): OutputStream
    fun create(parent: PhoneEntry, name: String, directory: Boolean): PhoneEntry
    fun move(entry: PhoneEntry, parent: PhoneEntry, destination: PhoneEntry, name: String)
    fun delete(entry: PhoneEntry, recursive: Boolean, check: () -> Unit = {})
}

internal class PhoneFolder(private val resolver: ContentResolver, private val tree: Uri) : FolderAccess {
    private val rootId = DocumentsContract.getTreeDocumentId(tree)
    private val columns = arrayOf(
        Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
        Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
    )

    override fun resolve(path: String): PhoneEntry {
        val root = PhoneEntry(rootId, "", true)
        return if (path.isEmpty()) readDocument(document(root)) else resolvePhoneEntry(root, path, ::children)
    }

    override fun document(entry: PhoneEntry): Uri =
        DocumentsContract.buildDocumentUriUsingTree(tree, entry.id)

    private fun documents(uri: Uri, visit: (PhoneEntry) -> Boolean) {
        val cursor = resolver.query(uri, columns, null, null, null) ?: throw IOException()
        cursor.use {
            val idColumn = it.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
            val nameColumn = it.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
            val mimeColumn = it.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
            val sizeColumn = it.getColumnIndex(Document.COLUMN_SIZE)
            val modifiedColumn = it.getColumnIndex(Document.COLUMN_LAST_MODIFIED)
            while (it.moveToNext()) {
                val id = it.getString(idColumn) ?: continue
                val name = it.getString(nameColumn) ?: continue
                val mimeType = it.getString(mimeColumn)
                val directory = mimeType == Document.MIME_TYPE_DIR
                val size = if (sizeColumn >= 0 && !it.isNull(sizeColumn) && !directory) it.getLong(sizeColumn) else null
                val modified = if (modifiedColumn >= 0 && !it.isNull(modifiedColumn)) it.getLong(modifiedColumn) else null
                if (!visit(PhoneEntry(id, name, directory, size, modified, mimeType))) break
            }
        }
    }

    private fun readDocument(uri: Uri): PhoneEntry {
        var entry: PhoneEntry? = null
        documents(uri) {
            entry = it
            false
        }
        return requireNotNull(entry) { "file_not_found" }
    }

    override fun child(parent: PhoneEntry, name: String) = phoneChild(parent, name, ::children)

    override fun children(parent: String, visit: (PhoneEntry) -> Boolean) =
        documents(DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)) {
            if (validPhoneName(it.name)) visit(it) else true
        }

    override fun input(entry: PhoneEntry) = resolver.openInputStream(document(entry)) ?: throw IOException()

    override fun output(entry: PhoneEntry) = resolver.openOutputStream(document(entry), "wt") ?: throw IOException()

    override fun create(parent: PhoneEntry, name: String, directory: Boolean): PhoneEntry {
        require(child(parent, name) == null) { "file_exists" }
        val mimeType = if (directory) Document.MIME_TYPE_DIR else phoneMimeType(name)
        val uri = DocumentsContract.createDocument(resolver, document(parent), mimeType, name) ?: throw IOException()
        val id = DocumentsContract.getDocumentId(uri)
        val created = readDocument(DocumentsContract.buildDocumentUriUsingTree(tree, id))
        if (created.name != name || created.directory != directory) {
            // Some providers silently choose a different extension or append a collision suffix.
            delete(created, recursive = false)
            throw IllegalArgumentException("file_name_refused")
        }
        return created
    }

    override fun move(entry: PhoneEntry, parent: PhoneEntry, destination: PhoneEntry, name: String) {
        val source = document(entry)
        if (parent.id == destination.id) {
            DocumentsContract.renameDocument(resolver, source, name) ?: throw IOException()
            return
        }
        // The provider moves under the original name before it can rename at the destination.
        require(child(destination, entry.name) == null) { "file_exists" }
        val moved = DocumentsContract.moveDocument(resolver, source, document(parent), document(destination))
            ?: throw IOException()
        if (entry.name == name) return
        val movedId = DocumentsContract.getDocumentId(moved)
        val movedInTree = DocumentsContract.buildDocumentUriUsingTree(tree, movedId)
        try {
            DocumentsContract.renameDocument(resolver, movedInTree, name) ?: throw IOException()
        } catch (e: Exception) {
            // Roll back only if the intermediate document is still present and the old name is free.
            runCatching {
                if (child(destination, entry.name)?.id == movedId && child(parent, entry.name) == null) {
                    DocumentsContract.moveDocument(resolver, movedInTree, document(destination), document(parent))
                }
            }
            throw e
        }
    }

    override fun delete(entry: PhoneEntry, recursive: Boolean, check: () -> Unit) {
        require(entry.id != rootId) { "invalid_path" }
        if (entry.directory && !recursive) {
            documents(DocumentsContract.buildChildDocumentsUriUsingTree(tree, entry.id)) { throw IOException() }
        }
        check()
        if (!DocumentsContract.deleteDocument(resolver, document(entry))) throw IOException()
    }
}

internal class StorageFolder(private val root: File) : FolderAccess {
    private fun checked(id: String): File {
        val file = File(id)
        require(file.toPath().startsWith(root.toPath()) && file.canonicalFile == file &&
            !Files.isSymbolicLink(file.toPath())) { "invalid_path" }
        return file
    }

    private fun entry(file: File): PhoneEntry? {
        val attributes = try {
            Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return null
        }
        require(attributes.isRegularFile || attributes.isDirectory) { "file_unavailable" }
        return PhoneEntry(
            file.path, file.name, attributes.isDirectory,
            attributes.size().takeUnless { attributes.isDirectory }, attributes.lastModifiedTime().toMillis(),
            fileKey = attributes.fileKey(),
        )
    }

    override fun resolve(path: String): PhoneEntry {
        val start = requireNotNull(entry(checked(root.path))) { "file_not_found" }
        if (path.isEmpty()) return start
        return phonePathParts(path).fold(start) { parent, part ->
            requireNotNull(child(parent, part)) { "file_not_found" }
        }
    }

    override fun document(entry: PhoneEntry): Uri = Uri.fromFile(checked(entry.id))

    override fun child(parent: PhoneEntry, name: String): PhoneEntry? {
        require(parent.directory) { "not_directory" }
        return entry(sharedChild(checked(parent.id), name))
    }

    override fun children(parent: String, visit: (PhoneEntry) -> Boolean) {
        val directory = checked(parent)
        if (!sharedDirectory(root, directory)) throw IOException()
        Files.newDirectoryStream(directory.toPath()).use { stream ->
            for (path in stream) {
                val file = path.toFile()
                if (!validPhoneName(file.name) || Files.isSymbolicLink(path) || !file.canRead()) continue
                if (!file.isFile && !file.isDirectory) continue
                val candidate = entry(checked(file.path)) ?: continue
                if (!visit(candidate)) break
            }
        }
    }

    override fun input(entry: PhoneEntry): InputStream =
        Files.newInputStream(checked(entry.id).toPath(), LinkOption.NOFOLLOW_LINKS)

    override fun output(entry: PhoneEntry): OutputStream = Files.newOutputStream(
        checked(entry.id).toPath(), StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING,
        LinkOption.NOFOLLOW_LINKS,
    )

    override fun create(parent: PhoneEntry, name: String, directory: Boolean): PhoneEntry {
        require(parent.directory) { "not_directory" }
        val file = sharedChild(checked(parent.id), name)
        try {
            if (directory) Files.createDirectory(file.toPath()) else Files.createFile(file.toPath())
        } catch (_: FileAlreadyExistsException) {
            throw IllegalArgumentException("file_exists")
        }
        return entry(file) ?: throw IOException()
    }

    override fun move(entry: PhoneEntry, parent: PhoneEntry, destination: PhoneEntry, name: String) {
        require(destination.directory) { "not_directory" }
        val target = sharedChild(checked(destination.id), name)
        Files.move(checked(entry.id).toPath(), target.toPath())
    }

    override fun delete(entry: PhoneEntry, recursive: Boolean, check: () -> Unit) {
        val path = checked(entry.id).toPath()
        require(path != root.toPath()) { "invalid_path" }
        if (!entry.directory || !recursive) {
            check()
            Files.delete(path)
            return
        }
        // The default walk does not follow symlinks. A link is deleted as a link.
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                check()
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                check()
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                check()
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }
}
