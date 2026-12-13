package ai.nuphos.phonecontrol

import java.nio.charset.CharacterCodingException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PhoneFilesTest {
    private val root = PhoneEntry("root", "", true)
    private val folder = PhoneEntry("dir-id", "笔记", true)
    private val file = PhoneEntry("opaque:42", "a.txt", false)

    @Test fun resolvesOnlyProviderChildrenAndRejectsDuplicateNames() {
        val entries = mapOf(root.id to listOf(folder), folder.id to listOf(file))
        fun resolve(path: String) = resolvePhoneEntry(root, path) { id, visit ->
            entries.getValue(id).forEach { visit(it) }
        }
        assertEquals(root, resolve(""))
        assertEquals(file, resolve("笔记/a.txt"))
        for (path in listOf("a.txt", "笔记/a.txt/child", "笔记/missing")) {
            assertThrows(IllegalArgumentException::class.java) { resolve(path) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            resolvePhoneEntry(root, "a.txt") { _, visit -> visit(file); visit(file.copy(id = "another")) }
        }
    }

    @Test fun invalidPathsNeverQueryTheProvider() {
        for (path in listOf("/private", "..", "a/../b", "./a", "a//b", "a/", "a\\b", "content://other", "a\u0000b")) {
            assertThrows(IllegalArgumentException::class.java) {
                resolvePhoneEntry(root, path) { _, _ -> error("queried") }
            }
        }
    }

    @Test fun listsPagesWithoutSkippingOrRepeatingTheBoundary() {
        val entries = (1..100).map { file.copy(name = "$it.txt") }
        fun page(offset: Int) = phonePage(offset) { visit -> entries.all(visit) }
        val (first, next) = page(0)
        assertEquals(50, next)
        val (second, end) = page(requireNotNull(next))
        assertEquals(entries, first + second)
        assertEquals(null, end)
        assertEquals(emptyList<PhoneEntry>(), page(100).first)
    }

    @Test fun readsExactUtf8IncludingLineEndings() {
        val text = "设备 A01，温度 26.5℃\r\n第二行\n"
        assertEquals(text, readPhoneText(text.byteInputStream()))
        assertEquals("", readPhoneText("".byteInputStream()))
    }

    @Test fun refusesTruncationAndInvalidUtf8() {
        val limit = "界".repeat(MAX_FILE_BYTES / 3) + "x"
        assertEquals(limit, readPhoneText(limit.byteInputStream()))
        assertThrows(IllegalArgumentException::class.java) {
            readPhoneText((limit + "y").byteInputStream())
        }
        assertThrows(CharacterCodingException::class.java) {
            readPhoneText(byteArrayOf(0xc0.toByte()).inputStream())
        }
    }

    @Test fun pagesBeyond64KiBWithoutSplittingUtf8OrChangingLineEndings() {
        val text = "a".repeat(MAX_FILE_BYTES - 2) + "😀设备\r\n第二行\n"
        val first = readPhoneTextPage(text.byteInputStream(), 0, MAX_FILE_BYTES)
        assertEquals(MAX_FILE_BYTES - 2, first.nextOffset)
        val second = readPhoneTextPage(text.byteInputStream(), requireNotNull(first.nextOffset), MAX_FILE_BYTES)
        assertEquals(null, second.nextOffset)
        assertEquals(text, first.data + second.data)
        assertThrows(CharacterCodingException::class.java) {
            readPhoneTextPage(text.byteInputStream(), MAX_FILE_BYTES - 1, MAX_FILE_BYTES)
        }
    }

    @Test fun binaryPagesKeepEveryByteAndFinishAtEof() {
        val bytes = ByteArray(MAX_BINARY_PAGE_BYTES * 2 + 1) { it.toByte() }
        val first = readPhoneBinaryPage(bytes.inputStream(), 0, MAX_BINARY_PAGE_BYTES)
        val second = readPhoneBinaryPage(bytes.inputStream(), requireNotNull(first.nextOffset), MAX_BINARY_PAGE_BYTES)
        val third = readPhoneBinaryPage(bytes.inputStream(), requireNotNull(second.nextOffset), MAX_BINARY_PAGE_BYTES)
        assertEquals(MAX_BINARY_PAGE_BYTES, first.nextOffset)
        assertEquals(MAX_BINARY_PAGE_BYTES * 2, second.nextOffset)
        assertEquals(null, third.nextOffset)
        assertArrayEquals(bytes, first.data + second.data + third.data)
    }

    @Test fun validatesPdfPageWindows() {
        assertEquals(1..10, phonePdfPageRange(null))
        assertEquals(55..55, phonePdfPageRange("55"))
        assertEquals(10..59, phonePdfPageRange("10-59"))
        for (range in listOf("0", "2-1", "10-60", "1-", "1-2147483648")) {
            assertThrows(IllegalArgumentException::class.java) { phonePdfPageRange(range) }
        }
    }

    @Test fun cancellationAndSelectionChangesCannotWrite() = runBlocking {
        assertEquals("cancelled", replacePhoneText("old", "new", { false }, { "old" }) { error("wrote") })
        assertEquals("file_changed", replacePhoneText("old", "new", { true }, { null }) { error("wrote") })
        assertEquals("file_changed", replacePhoneText("old", "new", { true }, { "changed" }) { error("wrote") })
    }

    @Test fun overwritesOnceAndChecksTheReadback() = runBlocking {
        var actual = "old"
        var writes = 0
        val outcome = replacePhoneText(actual, "设备", { true }, { actual }) {
            actual = "设"
            writes++
        }
        assertEquals("result_unknown", outcome)
        assertEquals(1, writes)
        assertEquals(null, replacePhoneText(actual, "设备", { true }, { actual }) { actual = "设备" })
    }
}
