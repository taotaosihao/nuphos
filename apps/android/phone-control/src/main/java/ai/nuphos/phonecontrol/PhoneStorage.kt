package ai.nuphos.phonecontrol

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Shared storage volumes, including removable media currently mounted for this user. */
object PhoneStorage {
    fun roots(context: Context): List<File> =
        context.getSystemService(StorageManager::class.java).storageVolumes
            .filter { it.state == Environment.MEDIA_MOUNTED || it.state == Environment.MEDIA_MOUNTED_READ_ONLY }
            .mapNotNull { it.directory }

    internal fun available(context: Context, folder: File): Boolean =
        Environment.isExternalStorageManager() && roots(context).any { root ->
            sharedDirectory(root, folder)
        }

    fun directories(context: Context, folder: File): List<File> {
        if (!available(context, folder)) throw IOException()
        return (folder.listFiles() ?: throw IOException()).filter {
            it.isDirectory && it.canRead() && validPhoneName(it.name) && !Files.isSymbolicLink(it.toPath())
        }.sortedBy { it.name.lowercase() }
    }

    fun select(context: Context, folder: File): Boolean {
        if (PhoneControlHost.isRunning() || !available(context, folder)) return false
        PhoneFiles.selectStorage(context, folder)
        return true
    }
}

internal fun sharedDirectory(root: File, folder: File): Boolean {
    val path = folder.toPath()
    return path.startsWith(root.toPath()) && path == path.normalize() &&
        folder.canonicalFile == folder && folder.isDirectory && folder.canRead()
}

// Never follow a link from the selected directory, even if another folder is readable by the app.
internal fun sharedChild(parent: File, name: String): File {
    require(validPhoneName(name)) { "invalid_path" }
    val file = File(parent, name)
    require(file.canonicalFile == file && !Files.isSymbolicLink(file.toPath())) { "invalid_path" }
    return file
}
