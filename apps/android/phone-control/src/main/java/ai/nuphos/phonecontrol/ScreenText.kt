package ai.nuphos.phonecontrol

import android.graphics.BitmapFactory
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class RecognizedLine(val text: String, val x: Int, val y: Int)

internal data class ScreenRecognition(
    val text: String, val width: Int, val height: Int, val lines: List<RecognizedLine>,
)

internal suspend fun recognizeScreen(jpeg: ByteArray): String = recognizeScreenLines(jpeg)?.text.orEmpty()

// ML Kit owns the bitmap until its task finishes, even if the caller has gone away.
internal suspend fun recognizeScreenLines(jpeg: ByteArray): ScreenRecognition? = withContext(Dispatchers.Default) {
    withTimeoutOrNull(5000) {
        val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return@withTimeoutOrNull null
        val width = bitmap.width
        val height = bitmap.height
        val client = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        suspendCancellableCoroutine { pending ->
            try {
                client.process(InputImage.fromBitmap(bitmap, 0)).addOnCompleteListener { task ->
                    bitmap.recycle()
                    client.close()
                    if (!pending.isActive) return@addOnCompleteListener
                    val result = if (task.isSuccessful) task.result else null
                    val lines = result?.textBlocks?.asSequence()?.flatMap { it.lines.asSequence() }
                        ?.mapNotNull { line ->
                            val bounds = line.boundingBox ?: return@mapNotNull null
                            val text = line.text.trim().take(512)
                            if (text.isEmpty() || bounds.isEmpty) null
                            else RecognizedLine(text, bounds.centerX(), bounds.centerY())
                        }?.take(50)?.toList().orEmpty()
                    pending.resume(result?.let { ScreenRecognition(it.text, width, height, lines) })
                }
            } catch (e: RuntimeException) {
                bitmap.recycle()
                client.close()
                throw e
            }
        }
    }
}
