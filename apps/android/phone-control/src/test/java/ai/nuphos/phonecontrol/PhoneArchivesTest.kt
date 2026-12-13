package ai.nuphos.phonecontrol

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhoneArchivesTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun roundTripsFilesAndEmptyFoldersWithinTheSelectedRoot() {
        val root = temporary.newFolder("selected").canonicalFile
        val original = File(root, "资料").apply { mkdir() }
        File(original, "空目录").mkdir()
        File(original, "笔记.txt").writeText("原文\r\n")
        val folder = StorageFolder(root)
        val zipPath = temporary.newFile("round-trip.zip")
        zipPhoneFiles(folder, listOf("资料" to folder.resolve("资料")), zipPath) { }
        ZipFile(zipPath).use { zip ->
            val layout = phoneZipLayout(zip)
            assertEquals(setOf("资料", "资料/空目录", "资料/笔记.txt"), layout.keys)
            val creation = PhoneFileCreation(folder) { }
            val destination = creation.create(folder.resolve(""), "解压", directory = true)
            unzipPhoneFiles(zip, layout, folder, creation, destination) { }
            assertEquals("原文\r\n", File(root, "解压/资料/笔记.txt").readText())
            assertTrue(File(root, "解压/资料/空目录").isDirectory)
        }
    }

    @Test fun refusesTraversalAbsolutePathsAndFileDirectoryConflicts() {
        val file = temporary.newFile("unsafe.zip")
        for (names in listOf(listOf("../escaped"), listOf("/absolute"), listOf("C:/absolute"),
            listOf("a\\b"), listOf("a", "a/b"), listOf("a/b", "a"))) {
            ZipOutputStream(file.outputStream()).use { zip ->
                for (name in names) { zip.putNextEntry(ZipEntry(name)); zip.closeEntry() }
            }
            ZipFile(file).use { zip ->
                assertThrows(IllegalArgumentException::class.java) { phoneZipLayout(zip) }
            }
        }
    }

    @Test fun rollbackPreservesFilesThatWereNotCreatedByTheOperation() {
        val root = temporary.newFolder("selected").canonicalFile
        val folder = StorageFolder(root)
        val creation = PhoneFileCreation(folder) { }
        val dest = creation.create(folder.resolve(""), "new", directory = true)
        creation.create(dest, "partial", directory = false)
        File(root, "new/user-file").writeText("keep")
        creation.rollBack()
        assertFalse(File(root, "new/partial").exists())
        assertEquals("keep", File(root, "new/user-file").readText())
    }
}
