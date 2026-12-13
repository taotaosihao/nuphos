package ai.nuphos.phonecontrol

import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.CharacterCodingException

internal const val MAX_FILE_BYTES = 64 * 1024
internal const val MAX_BINARY_PAGE_BYTES = 48 * 1024
internal const val MAX_FILE_OFFSET = 64 * 1024 * 1024

internal data class PhonePage<T>(val data: T, val nextOffset: Int?)

internal fun readPhoneText(input: InputStream): String {
    val bytes = input.readNBytes(MAX_FILE_BYTES + 1)
    require(bytes.size <= MAX_FILE_BYTES) { "file_too_large" }
    return bytes.decodeToString(throwOnInvalidSequence = true)
}

private fun readPhoneWindow(input: InputStream, offset: Int, limit: Int, check: () -> Unit): ByteArray {
    var remaining = offset
    while (remaining > 0) {
        check()
        val skipped = input.skip(minOf(remaining, 64 * 1024).toLong()).toInt()
        if (skipped > 0) {
            remaining -= skipped
        } else {
            if (input.read() == -1) return ByteArray(0)
            remaining--
        }
    }
    return input.readNBytes(limit + 1)
}

internal fun readPhoneTextPage(
    input: InputStream, offset: Int, limit: Int, check: () -> Unit = {},
): PhonePage<String> {
    val bytes = readPhoneWindow(input, offset, limit, check)
    var end = minOf(bytes.size, limit)
    if (bytes.size > limit) {
        // Leave a UTF-8 character that crosses the boundary entirely for the next page.
        while (end > 0 && (bytes[end].toInt() and 0xc0) == 0x80) end--
    }
    if (end == 0 && bytes.isNotEmpty()) throw CharacterCodingException()
    val text = bytes.decodeToString(0, end, throwOnInvalidSequence = true)
    return PhonePage(text, if (end < bytes.size) offset + end else null)
}

internal fun readPhoneBinaryPage(
    input: InputStream, offset: Int, limit: Int, check: () -> Unit = {},
): PhonePage<ByteArray> {
    val bytes = readPhoneWindow(input, offset, limit, check)
    return if (bytes.size > limit) PhonePage(bytes.copyOf(limit), offset + limit) else PhonePage(bytes, null)
}

internal fun copyPhoneBytes(
    input: InputStream,
    output: OutputStream,
    limit: Long,
    limitError: String,
    check: () -> Unit,
): Long {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0L
    while (true) {
        check()
        val count = input.read(buffer)
        if (count == -1) return total
        total += count
        require(total <= limit) { limitError }
        output.write(buffer, 0, count)
    }
}
