package ai.nuphos.phonecontrol

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Base64
import androidx.annotation.RequiresApi
import androidx.core.graphics.scale
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal fun scaledWindow(width: Int, height: Int): Pair<Int, Int> {
    val scale = minOf(1.0, 1440.0 / maxOf(width, height))
    return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
}

internal suspend fun phoneScreenshot(
    service: PhoneAccessibilityService, screen: ScreenActions, target: String
): JSONObject {
    fun failure(reason: String) = JSONObject().put("error", reason)
    // Earlier releases only expose a whole-display capture, which can include other apps.
    if (Build.VERSION.SDK_INT < 34) return failure("window_capture_requires_android_14")
    val root = screen.root() ?: return failure("window_unavailable")
    if (target.isBlank() || root.packageName?.toString() != target) return failure("wrong_window")
    val id = root.windowId
    val image = withTimeoutOrNull(5000) { captureWindow(service, id) }
        ?: return failure("window_capture_failed")
    try {
        val result = withContext(Dispatchers.Default) { compressPhoneImage(image) }
        val current = screen.root()
        if (current?.windowId != id || current.packageName?.toString() != target) return failure("wrong_window")
        return result
    } finally {
        image.recycle()
    }
}

@RequiresApi(34)
private suspend fun captureWindow(service: PhoneAccessibilityService, id: Int): Bitmap? =
    suspendCancellableCoroutine { pending ->
        service.takeScreenshotOfWindow(id, service.mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                result.hardwareBuffer.use { buffer ->
                    if (!pending.isActive) return
                    val image = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                    pending.resume(image) { _, dropped, _ -> dropped?.recycle() }
                }
            }

            override fun onFailure(errorCode: Int) {
                if (pending.isActive) pending.resume(null)
            }
        })
    }

@RequiresApi(34)
internal suspend fun windowJpeg(service: PhoneAccessibilityService, id: Int): ByteArray? {
    val image = withTimeoutOrNull(5000) { captureWindow(service, id) } ?: return null
    return try {
        withContext(Dispatchers.Default) { compressBytes(image) }
    } finally {
        image.recycle()
    }
}

internal fun compressPhoneImage(image: Bitmap): JSONObject {
    val (width, height) = scaledWindow(image.width, image.height)
    return jpegImage(compressBytes(image), width, height)
}

private fun compressBytes(image: Bitmap): ByteArray {
    val (width, height) = scaledWindow(image.width, image.height)
    val scaled = image.scale(width, height)
    try {
        val bytes = ByteArrayOutputStream()
        check(scaled.compress(Bitmap.CompressFormat.JPEG, 78, bytes)) { "window_capture_failed" }
        return bytes.toByteArray()
    } finally {
        if (scaled !== image) scaled.recycle()
    }
}

internal fun phonePreviewImage(bytes: ByteArray): JSONObject {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    check(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outMimeType == "image/jpeg") {
        "screenshot_unavailable"
    }
    return jpegImage(bytes, bounds.outWidth, bounds.outHeight)
}

private fun jpegImage(bytes: ByteArray, width: Int, height: Int): JSONObject =
    JSONObject().put("width", width).put("height", height)
        .put("mimeType", "image/jpeg")
        .put("imageBase64", Base64.encodeToString(bytes, Base64.NO_WRAP))
