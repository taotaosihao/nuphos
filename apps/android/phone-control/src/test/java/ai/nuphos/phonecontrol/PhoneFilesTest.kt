package ai.nuphos.phonecontrol

import java.nio.charset.CharacterCodingException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PhoneFilesTest {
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
