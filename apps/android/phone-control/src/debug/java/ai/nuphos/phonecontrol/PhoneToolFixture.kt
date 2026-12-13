package ai.nuphos.phonecontrol

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Paint
import android.util.Log
import android.view.View
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

// Runs only from the DUMP-protected debug fixture. Never accepts external tool arguments.
internal suspend fun Activity.verifyPhoneTools() {
    var clicked = false
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 84f }
    val sample = object : View(this) {
        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(android.graphics.Color.WHITE)
            canvas.drawText("SAMPLE 3804", 60f, 420f, paint)
        }
    }
    sample.setOnClickListener { clicked = true }
    setContentView(sample)
    delay(1000)
    val display = PhoneDisplaySession(this, false, {}, {})
    val tools = PhoneTools(display)
    suspend fun call(name: String, args: JSONObject = JSONObject()): JSONObject {
        check(sample.hasWindowFocus())
        val result = tools.call(JSONObject().put("tool", name).put("arguments", args))
        check(!result.has("error")) { "$name failed: ${result.optString("error")}" }
        return result
    }
    try {
        check(call("status").getBoolean("accessibility"))
        check(call("device_status").has("music"))
        check(call("app_info", JSONObject().put("package", packageName)).getString("package") == packageName)
        check(call("app_list", JSONObject().put("query", packageName)).getJSONArray("entries").length() > 0)
        check(call("app_guide", JSONObject().put("package", packageName)).has("note"))
        check(call("app_guide", JSONObject().put("package", "com.android.settings")).getString("guide").isNotBlank())
        Log.i("NuphosProbe", "PASS status, device_status, app_info, app_list, app_guide")
        withContext(Dispatchers.IO) { verifyDocuments() }
        Log.i("NuphosProbe", "PASS DOCX and PDF text extraction")
        val page = call("screen_read")
        check(page.getString("package") == packageName)
        val nodes = page.getJSONArray("nodes")
        val line = (0 until nodes.length()).map { nodes.getJSONObject(it) }
            .first { it.optString("source") == "ocr" && "3804" in it.optString("text") }
        delay(600)
        check(sample.hasWindowFocus())
        call("click", JSONObject().put("id", line.getString("id")))
        delay(300)
        check(clicked)
        Log.i("NuphosProbe", "PASS sparse canvas automatic OCR and click")
    } finally {
        display.close()
    }
}

private fun Activity.verifyDocuments() {
    val doc = ByteArrayOutputStream()
    ZipOutputStream(doc).use {
        it.putNextEntry(ZipEntry("word/document.xml"))
        it.write("<document><p><r><t>SAMPLE</t></r></p></document>".toByteArray())
    }
    check("SAMPLE" in extractPhoneDocument(this, "docx", null, { doc.toByteArray().inputStream() }, {}).text)
    PDFBoxResourceLoader.init(applicationContext)
    val pdf = ByteArrayOutputStream()
    PDDocument().use { document ->
        val page = PDPage()
        document.addPage(page)
        PDPageContentStream(document, page).use {
            it.beginText()
            it.setFont(PDType1Font.HELVETICA, 12f)
            it.newLineAtOffset(60f, 450f)
            it.showText("SAMPLE")
            it.endText()
        }
        document.save(pdf)
    }
    check("SAMPLE" in extractPhoneDocument(this, "pdf", "1", { pdf.toByteArray().inputStream() }, {}).text)
}
