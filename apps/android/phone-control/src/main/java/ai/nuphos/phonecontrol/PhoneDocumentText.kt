package ai.nuphos.phonecontrol

import android.content.Context
import android.util.Xml
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.io.InputStream
import java.io.Writer
import java.util.zip.ZipFile
import org.xmlpull.v1.XmlPullParser

private const val MAX_DOCUMENT_TEXT = 2 * 1024 * 1024
private const val MAX_OFFICE_XML = 8 * 1024 * 1024
private const val MAX_OFFICE_TOTAL_XML = 32 * 1024 * 1024
private val officeFormats = setOf("docx", "xlsx", "pptx")
private val pdfPages = Regex("([1-9][0-9]*)(?:-([1-9][0-9]*))?")

internal data class PhoneDocumentText(
    val text: String,
    val pageCount: Int? = null,
    val firstPage: Int? = null,
    val lastPage: Int? = null,
)

internal fun phoneDocumentFormat(name: String, mime: String?): String? =
    when (mime) {
        "application/pdf" -> "pdf"
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx"
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
        else -> name.substringAfterLast('.', "").lowercase().takeIf { it == "pdf" || it in officeFormats }
    }

internal fun phonePdfPageRange(spec: String?): IntRange {
    if (spec == null) return 1..10
    val parts = pdfPages.matchEntire(spec) ?: throw IllegalArgumentException("invalid_arguments")
    val first = parts.groupValues[1].toIntOrNull() ?: throw IllegalArgumentException("invalid_arguments")
    val last = parts.groups[2]?.value?.toIntOrNull()
    require(parts.groups[2] == null || last != null) { "invalid_arguments" }
    val end = last ?: first
    require(end >= first && end - first < 50) { "invalid_arguments" }
    return first..end
}

internal fun extractPhoneDocument(
    context: Context, format: String, pages: String?, open: () -> InputStream, check: () -> Unit,
): PhoneDocumentText {
    require(pages == null || format == "pdf") { "invalid_arguments" }
    val range = if (format == "pdf") phonePdfPageRange(pages) else null
    val temporary = File.createTempFile("phone-document-", ".$format", context.cacheDir)
    try {
        open().use { input -> temporary.outputStream().use { out ->
            copyPhoneBytes(input, out, MAX_FILE_OFFSET.toLong(), "file_too_large", check)
        } }
        return if (range == null) ZipFile(temporary).use { OfficeText(it, check).extract(format) }
        else pdfText(context, temporary, range, check)
    } finally {
        temporary.delete()
    }
}

private class DocumentWriter(private val check: () -> Unit) : Writer() {
    private val buffer = StringBuilder()

    override fun write(chars: CharArray, offset: Int, length: Int) {
        check()
        require(length <= MAX_DOCUMENT_TEXT - buffer.length) { "document_text_too_large" }
        buffer.append(chars, offset, length)
    }

    fun add(value: String) {
        check()
        require(value.length <= MAX_DOCUMENT_TEXT - buffer.length) { "document_text_too_large" }
        buffer.append(value)
    }

    override fun toString(): String = buffer.toString()
    override fun flush() = Unit
    override fun close() = Unit
}

private fun pdfText(context: Context, file: File, pages: IntRange, check: () -> Unit): PhoneDocumentText {
    PDFBoxResourceLoader.init(context.applicationContext)
    val scratch = MemoryUsageSetting.setupMixed(8L shl 20, 128L shl 20).setTempDir(context.cacheDir)
    val document = try {
        PDDocument.load(file, scratch)
    } catch (_: InvalidPasswordException) {
        throw IllegalArgumentException("document_encrypted")
    } catch (_: NoClassDefFoundError) {
        throw IllegalArgumentException("document_unsupported")
    }
    document.use {
        val count = it.numberOfPages
        if (count == 0) return PhoneDocumentText("", pageCount = 0)
        require(pages.first <= count) { "invalid_pdf_pages" }
        val end = minOf(pages.last, count)
        val output = DocumentWriter(check)
        PDFTextStripper().apply { startPage = pages.first; endPage = end; sortByPosition = true }
            .writeText(it, output)
        return PhoneDocumentText(output.toString(), count, pages.first, end)
    }
}

private class OfficeText(private val zip: ZipFile, private val check: () -> Unit) {
    private val text = DocumentWriter(check)
    private var xmlBytesRead = 0

    fun extract(format: String): PhoneDocumentText {
        require(zip.size() <= 4096) { "document_too_large" }
        when (format) {
            "docx" -> {
                require(zip.getEntry("word/document.xml") != null) { "invalid_document" }
                paragraphs("word/document.xml", word = true)
            }
            "pptx" -> parts("ppt/slides/slide").forEachIndexed { index, part ->
                text.add("--- slide ${index + 1} ---\n")
                paragraphs(part, word = false)
            }
            "xlsx" -> {
                val shared = sharedStrings()
                parts("xl/worksheets/sheet").forEachIndexed { index, part ->
                    text.add("--- sheet ${index + 1} ---\n")
                    sheet(part, shared)
                }
            }
        }
        return PhoneDocumentText(text.toString())
    }

    private fun parts(prefix: String): List<String> = zip.entries().asSequence().map { it.name }
        .mapNotNull { name ->
            if (!name.startsWith(prefix) || !name.endsWith(".xml")) return@mapNotNull null
            val index = name.removePrefix(prefix).removeSuffix(".xml").toIntOrNull() ?: return@mapNotNull null
            index to name
        }.sortedBy { it.first }.map { it.second }.toList().also {
            require(it.isNotEmpty()) { "invalid_document" }
            require(it.size <= 256) { "document_too_large" }
        }

    private fun xml(path: String, event: (XmlPullParser, Int) -> Unit) {
        val entry = zip.getEntry(path) ?: return
        val limit = minOf(MAX_OFFICE_XML, MAX_OFFICE_TOTAL_XML - xmlBytesRead)
        require(entry.size <= limit.toLong()) { "document_too_large" }
        val bytes = zip.getInputStream(entry).use { it.readNBytes(limit + 1) }
        require(bytes.size <= limit) { "document_too_large" }
        xmlBytesRead += bytes.size
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            setInput(bytes.inputStream(), null)
        }
        while (true) {
            check()
            val token = parser.nextToken()
            if (token == XmlPullParser.END_DOCUMENT) return
            require(token != XmlPullParser.DOCDECL) { "invalid_document" }
            event(parser, token)
        }
    }

    private fun paragraphs(path: String, word: Boolean) = xml(path) { parser, token ->
        when {
            token == XmlPullParser.START_TAG && parser.name == "t" -> text.add(parser.nextText())
            token == XmlPullParser.END_TAG && parser.name == "p" -> text.add("\n")
            word && token == XmlPullParser.START_TAG && parser.name == "tab" -> text.add("\t")
            word && token == XmlPullParser.START_TAG && (parser.name == "br" || parser.name == "cr") -> text.add("\n")
        }
    }

    private fun sharedStrings(): List<String> {
        val result = mutableListOf<String>()
        var part = StringBuilder()
        var total = 0
        xml("xl/sharedStrings.xml") { parser, token ->
            when {
                token == XmlPullParser.START_TAG && parser.name == "si" -> part = StringBuilder()
                token == XmlPullParser.START_TAG && parser.name == "t" -> {
                    val value = parser.nextText()
                    total += value.length
                    require(total <= MAX_DOCUMENT_TEXT) { "document_text_too_large" }
                    part.append(value)
                }
                token == XmlPullParser.END_TAG && parser.name == "si" -> {
                    require(result.size < 100_000) { "document_too_large" }
                    result.add(part.toString())
                }
            }
        }
        return result
    }

    private fun sheet(path: String, shared: List<String>) {
        var type: String? = null
        val value = StringBuilder()
        var cell = 0
        xml(path) { parser, token ->
            when {
                token == XmlPullParser.START_TAG && parser.name == "row" -> cell = 0
                token == XmlPullParser.START_TAG && parser.name == "c" -> {
                    type = parser.getAttributeValue(null, "t")
                    value.setLength(0)
                }
                token == XmlPullParser.START_TAG && parser.name == "v" -> value.append(parser.nextText())
                token == XmlPullParser.START_TAG && parser.name == "t" && type == "inlineStr" ->
                    value.append(parser.nextText())
                token == XmlPullParser.END_TAG && parser.name == "c" -> {
                    if (cell++ > 0) text.add("\t")
                    val cellValue = value.toString()
                    text.add(if (type == "s") cellValue.toIntOrNull()?.let(shared::getOrNull).orEmpty() else cellValue)
                }
                token == XmlPullParser.END_TAG && parser.name == "row" -> text.add("\n")
            }
        }
    }
}
