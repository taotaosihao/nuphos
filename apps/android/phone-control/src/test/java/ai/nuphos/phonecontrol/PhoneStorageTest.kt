package ai.nuphos.phonecontrol

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhoneStorageTest {
    @get:Rule val storage = TemporaryFolder()

    @Test fun volumeRootAndDownloadsCanBeSelectedButNotSiblings() {
        val root = storage.root.canonicalFile
        val downloads = storage.newFolder("Download").canonicalFile
        val other = storage.newFolder("Download-copy").canonicalFile
        assertTrue(sharedDirectory(root, root))
        assertTrue(sharedDirectory(root, downloads))
        assertFalse(sharedDirectory(downloads, other))
        assertFalse(sharedDirectory(downloads, File(downloads, "../Download-copy")))
    }

    @Test fun sharedFilesUseTheSameRelativePathsAsDocumentTrees() {
        val root = storage.root.canonicalFile
        val sub = storage.newFolder("子目录").canonicalFile
        val text = File(sub, "笔记.md").apply { writeText("你好") }
        val folder = StorageFolder(root)
        assertEquals(root.path, folder.resolve("").id)
        assertEquals(text.path, folder.resolve("子目录/笔记.md").id)
        val names = mutableListOf<String>()
        folder.children(sub.path) { names.add(it.name) }
        assertEquals(listOf("笔记.md"), names)
        for (path in listOf("/etc/passwd", "../sibling", "子目录/../other", "子目录/missing")) {
            assertThrows(IllegalArgumentException::class.java) { folder.resolve(path) }
        }
    }

    @Test fun aSymlinkCannotExtendTheSelectedFolder() {
        val root = storage.newFolder("allowed").canonicalFile
        val other = storage.newFolder("other").canonicalFile
        File(other, "sample").writeText("outside")
        Files.createSymbolicLink(File(root, "link").toPath(), other.toPath())
        val folder = StorageFolder(root)
        folder.children(root.path) { error("unexpected link") }
        assertThrows(IllegalArgumentException::class.java) { folder.resolve("link/sample") }
    }

    @Test fun storageMutationsRefuseReplacementAndLinks() {
        val root = storage.newFolder("allowed").canonicalFile
        val outside = storage.newFolder("outside").canonicalFile
        val outsideFile = File(outside, "sample").apply { writeText("original") }
        val folder = StorageFolder(root)
        val parent = folder.resolve("")
        val sub = folder.create(parent, "sub", directory = true)
        val file = folder.create(sub, "file", directory = false)
        folder.output(file).use { it.write(byteArrayOf(0, 127, -1)) }
        assertEquals(listOf<Byte>(0, 127, -1), folder.input(file).use { it.readBytes().toList() })
        assertThrows(IllegalArgumentException::class.java) { folder.create(sub, "file", directory = false) }
        Files.createSymbolicLink(File(root, "link").toPath(), outsideFile.toPath())
        assertThrows(IllegalArgumentException::class.java) { folder.move(file, sub, parent, "link") }
        folder.move(file, sub, parent, "renamed")
        assertEquals(3L, folder.resolve("renamed").size)
        assertThrows(IllegalArgumentException::class.java) { folder.resolve("sub/file") }
        assertThrows(IllegalArgumentException::class.java) { folder.delete(parent, recursive = true) }
        Files.createSymbolicLink(File(root, "sub/other").toPath(), outside.toPath())
        folder.delete(folder.resolve("sub"), recursive = true)
        assertFalse(File(root, "sub").exists())
        assertEquals("original", outsideFile.readText())
    }
}
