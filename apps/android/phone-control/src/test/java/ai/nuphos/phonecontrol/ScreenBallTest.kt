package ai.nuphos.phonecontrol

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertThrows

class ScreenBallTest {
    private fun node(text: String, description: String = "") =
        Element("View", "", text, description, 1, 2, false, false, false, true, null, false)

    @Test fun textPrefersLabelsAndSkipsDuplicateNodes() {
        assertEquals("标题\n返回", screenExcerpt(listOf(node(" 标题 ", "image"), node("标题"), node("", "返回"), node(""))))
    }

    @Test fun boundDoesNotSplitEmoji() {
        val prefix = "a".repeat(7999)
        assertEquals(prefix, screenExcerpt(listOf(node(prefix + "🙂"))))
    }

    @Test fun singleTapSkipsImageWhenTextIsAvailable() = runBlocking {
        var shots = 0
        val page = screenContent(false, { "hello" }) { shots++; null }
        assertEquals(ScreenContent("hello", null), page)
        assertEquals(0, shots)
    }

    @Test fun aMissingOrBrokenTreeCanStillProduceAnImage() = runBlocking {
        val image = byteArrayOf(1)
        assertEquals(ScreenContent("识别出的文字", image), screenContent(false, { "" }, { "识别出的文字" }) { image })
        assertEquals(image, screenContent(true, { error("tree unavailable") }, { error("OCR failed") }) { image }?.image)
        assertEquals(ScreenContent("hello", image), screenContent(true, { "hello" }) { image })
    }

    @Test fun aRejectedScreenshotKeepsTextWithoutReusingAnOldImage() = runBlocking {
        assertEquals(ScreenContent("text", null), screenContent(true, { "text" }) { throw SecurityException() })
        assertEquals(null, screenContent(true, { "" }) { null })
    }

    @Test fun cancellationDoesNotStartTheOtherSource() {
        assertThrows(CancellationException::class.java) {
            runBlocking { screenContent(true, { throw CancellationException() }) { null } }
        }
    }
}
