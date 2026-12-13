package ai.nuphos.phonecontrol

import java.io.File
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal const val MAX_ARCHIVE_BYTES = 64L * 1024 * 1024
private const val MAX_ARCHIVE_ENTRIES = 1024
private val drivePath = Regex("^[A-Za-z]:")

internal class PhoneFileCreation(private val folder: FolderAccess, private val check: () -> Unit) {
    private val created = mutableListOf<Pair<PhoneEntry, PhoneEntry>>()

    fun create(parent: PhoneEntry, name: String, directory: Boolean): PhoneEntry {
        check()
        return folder.create(parent, name, directory).also { created.add(parent to it) }
    }

    fun rollBack() {
        // Remove only our entries. In particular, don't delete any new contents a user added to a directory.
        for ((parent, entry) in created.asReversed()) {
            runCatching {
                if (entry.sameTarget(folder.child(parent, entry.name))) folder.delete(entry, recursive = false)
            }
        }
    }
}

internal fun zipPhoneFiles(
    folder: FolderAccess, paths: List<Pair<String, PhoneEntry>>, temporary: File, check: () -> Unit,
) {
    var bytes = 0L
    val entries = HashSet<String>()
    ZipOutputStream(temporary.outputStream().buffered()).use { zip ->
        fun add(path: String, entry: PhoneEntry) {
            check()
            phonePathParts(path)
            require(entries.add(path)) { "archive_duplicate_path" }
            require(entries.size <= MAX_ARCHIVE_ENTRIES) { "archive_too_large" }
            zip.putNextEntry(ZipEntry(if (entry.directory) "$path/" else path))
            if (!entry.directory) {
                bytes += folder.input(entry).use { input ->
                    copyPhoneBytes(input, zip, MAX_ARCHIVE_BYTES - bytes, "archive_too_large", check)
                }
            }
            zip.closeEntry()
            if (entry.directory) {
                val children = mutableListOf<PhoneEntry>()
                folder.children(entry.id) {
                    check()
                    require(children.size < MAX_ARCHIVE_ENTRIES - entries.size) { "archive_too_large" }
                    children.add(it)
                    true
                }
                for (child in children) add("$path/${child.name}", child)
            }
        }
        for ((path, entry) in paths) add(path, entry)
    }
    require(temporary.length() <= MAX_ARCHIVE_BYTES) { "archive_too_large" }
}

// A null entry denotes a directory, including parents omitted by the archive writer.
internal fun phoneZipLayout(zip: ZipFile): Map<String, ZipEntry?> {
    require(zip.size() <= MAX_ARCHIVE_ENTRIES) { "archive_too_large" }
    val entries = LinkedHashMap<String, ZipEntry?>()
    val explicit = HashSet<String>()
    var bytes = 0L
    for (entry in zip.entries()) {
        val path = if (entry.isDirectory) entry.name.dropLast(1) else entry.name
        val names = try {
            phonePathParts(path)
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("invalid_archive")
        }
        require(!drivePath.containsMatchIn(path)) { "invalid_archive" }
        require(explicit.add(path)) { "archive_duplicate_path" }
        var parent = ""
        for (name in names.dropLast(1)) {
            parent = if (parent.isEmpty()) name else "$parent/$name"
            require(entries[parent] == null) { "archive_duplicate_path" }
            entries.putIfAbsent(parent, null)
        }
        if (!entry.isDirectory) {
            require(!entries.containsKey(path)) { "archive_duplicate_path" }
            require(entry.size in 0..(MAX_ARCHIVE_BYTES - bytes)) { "archive_too_large" }
            bytes += entry.size
            entries[path] = entry
        } else {
            require(entries[path] == null && entry.size == 0L) { "invalid_archive" }
            entries.putIfAbsent(path, null)
        }
        require(entries.size <= MAX_ARCHIVE_ENTRIES) { "archive_too_large" }
    }
    return entries
}

internal fun unzipPhoneFiles(
    zip: ZipFile,
    layout: Map<String, ZipEntry?>,
    folder: FolderAccess,
    creation: PhoneFileCreation,
    root: PhoneEntry,
    check: () -> Unit,
): Long {
    var bytes = 0L
    val directories = mutableMapOf("" to root)
    for ((path, entry) in layout) {
        val parent = directories.getValue(path.substringBeforeLast('/', ""))
        val target = creation.create(parent, path.substringAfterLast('/'), directory = entry == null)
        if (entry == null) {
            directories[path] = target
        } else {
            val crc = CRC32()
            val written = CheckedInputStream(zip.getInputStream(entry), crc).use { input ->
                folder.output(target).use { output ->
                    copyPhoneBytes(input, output, entry.size, "invalid_archive", check)
                }
            }
            require(written == entry.size && crc.value == entry.crc) { "invalid_archive" }
            bytes += written
        }
    }
    return bytes
}
