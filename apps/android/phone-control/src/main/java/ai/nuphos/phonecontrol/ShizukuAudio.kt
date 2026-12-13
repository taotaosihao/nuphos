// SPDX-License-Identifier: Apache-2.0
// Package-scoped audio isolation and recovery adapted from DSH-Android's ShellUserService.kt (f38c8bc).
package ai.nuphos.phonecontrol

import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException

/** Holds package AppOps while its task is on the isolated display. Used under the user service lock. */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
internal class ShizukuAudio(private val context: Context, ownerUid: Int) {
    private val journal = AtomicFile(File("/data/local/tmp/nuphos-phone-audio-$ownerUid"))
    private val entries = load()
    private val manager by lazy { context.getSystemService(AppOpsManager::class.java) }
    private val operations by lazy {
        listOf("OP_PLAY_AUDIO", "OP_TAKE_AUDIO_FOCUS").map { AppOpsManager::class.java.getField(it).getInt(null) }
    }
    private val getOps by lazy {
        AppOpsManager::class.java.getMethod("getOpsForPackage", Int::class.java, String::class.java, IntArray::class.java)
    }
    private val defaultMode by lazy { AppOpsManager::class.java.getMethod("opToDefaultMode", Int::class.java) }
    private val setMode by lazy {
        AppOpsManager::class.java.getMethod("setMode", Int::class.java, Int::class.java, String::class.java, Int::class.java)
    }
    private val effectiveMode by lazy {
        AppOpsManager::class.java.getMethod("unsafeCheckOpRawNoThrow", Int::class.java, Int::class.java, String::class.java)
    }

    fun holds(packageName: String) = packageName in entries

    fun isolate(packageName: String, uid: Int) {
        try {
            if (!holds(packageName)) {
                entries[packageName] = Previous(uid, packageModes(uid, packageName))
                try {
                    save()
                } catch (error: Exception) {
                    entries.remove(packageName)
                    throw error
                }
                try {
                    operations.forEach { op -> setMode.invoke(manager, op, uid, packageName, AppOpsManager.MODE_IGNORED) }
                    verify(packageName)
                } catch (error: Exception) {
                    restore(packageName)
                    throw error
                }
            } else {
                verify(packageName)
            }
        } catch (error: ShizukuDisplayFailure) {
            throw error
        } catch (_: Exception) {
            throw ShizukuDisplayFailure("virtual_display_audio_unavailable")
        }
    }

    fun verify(packageName: String) {
        val entry = checkNotNull(entries[packageName])
        try {
            demand(operations.all { effectiveMode.invoke(manager, it, entry.uid, packageName) == AppOpsManager.MODE_IGNORED },
                "virtual_display_audio_unavailable")
        } catch (_: Exception) {
            throw ShizukuDisplayFailure("virtual_display_audio_unavailable")
        }
    }

    fun restore(packageName: String) {
        val entry = entries[packageName] ?: return
        try {
            if (context.packageManager.getPackagesForUid(entry.uid)?.contains(packageName) == true) {
                val current = packageModes(entry.uid, packageName)
                val changed = operations.indices.filter { current[it] == AppOpsManager.MODE_IGNORED && current[it] != entry.modes[it] }
                changed.forEach { setMode.invoke(manager, operations[it], entry.uid, packageName, entry.modes[it]) }
                val restored = packageModes(entry.uid, packageName)
                check(changed.all { restored[it] == entry.modes[it] })
            }
            entries.remove(packageName)
            try {
                save()
            } catch (error: Exception) {
                entries[packageName] = entry
                throw error
            }
        } catch (_: Exception) {
            throw ShizukuDisplayFailure("virtual_display_audio_restore_failed")
        }
    }

    fun restoreAll() {
        var failure: ShizukuDisplayFailure? = null
        for (packageName in entries.keys.toList()) {
            try {
                restore(packageName)
            } catch (error: ShizukuDisplayFailure) {
                failure = error
            }
        }
        failure?.let { throw it }
    }

    private fun packageModes(uid: Int, packageName: String): List<Int> {
        val results = getOps.invoke(manager, uid, packageName, operations.toIntArray()) as List<*>?
        val packageOps = results?.singleOrNull()
        val ops = packageOps?.javaClass?.getMethod("getOps")?.invoke(packageOps) as List<*>?
        val modes = ops.orEmpty().filterNotNull().associate {
            (it.javaClass.getMethod("getOp").invoke(it) as Int) to (it.javaClass.getMethod("getMode").invoke(it) as Int)
        }
        return operations.map { modes[it] ?: defaultMode.invoke(null, it) as Int }
    }

    private fun load(): MutableMap<String, Previous> {
        val content = try {
            journal.readFully().toString(Charsets.UTF_8)
        } catch (_: FileNotFoundException) {
            return linkedMapOf()
        }
        return content.lineSequence().filter { it.isNotBlank() }.associateTo(linkedMapOf()) { line ->
            val (pkg, uid, play, focus) = line.split('\t')
            pkg to Previous(uid.toInt(), listOf(play.toInt(), focus.toInt()))
        }
    }

    private fun save() {
        val data = entries.entries.joinToString("\n") { (pkg, value) -> "$pkg\t${value.uid}\t${value.modes.joinToString("\t")}" }
        val output = journal.startWrite()
        try {
            output.write(data.toByteArray(Charsets.UTF_8))
            journal.finishWrite(output)
        } catch (error: Exception) {
            journal.failWrite(output)
            throw error
        }
    }

    private data class Previous(val uid: Int, val modes: List<Int>)
}
