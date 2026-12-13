package ai.nuphos.phonecontrol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenModelTest {
    private val item = Element("Button", "key", "1", "", 50, 80, false, true, false, true, null, false)

    @Test fun inputSurvivesEditingAndSmallLayoutChanges() {
        val ids = StableIds()
        val field = item.copy(editable = true)
        val first = ids.assign("form/1", listOf(field)).keys.single()
        val edited = field.copy(text = "设备 A01，温度 26.5℃", y = 90)
        assertEquals(first, ids.assign("form/1", listOf(edited)).keys.single())
    }

    @Test fun repeatedLabelsUseTheNearestUnusedElement() {
        val ids = StableIds()
        val other = item.copy(x = 90)
        val first = ids.assign("form/1", listOf(item, other)).keys.toList()
        val next = ids.assign("form/1", listOf(other, item)).keys.toList()
        assertEquals(first.reversed(), next)
    }

    @Test fun retiredOrReplacedTargetsCannotBeClickedByOldId() {
        val ids = StableIds()
        fun id(app: String, node: Element) = ids.assign(app, listOf(node)).keys.single()
        val first = id("calculator/1", item)
        assertNotEquals(first, id("calculator/1", item.copy(text = "2")))
        val again = id("calculator/1", item)
        assertNotEquals(first, again)
        assertNotEquals(again, id("calculator/2", item))
        assertNotEquals(id("form/1", item), id("form/1", item.copy(y = 150)))
    }

    @Test fun restartingControlRetiresThePreviousIds() {
        fun first() = StableIds().assign("form/1", listOf(item)).keys.single()
        assertNotEquals(first(), first())
    }

    @Test fun recognizedTargetsRetireWhenTextMovesOrDisappears() {
        val ids = StableIds("t", 12.0)
        val line = item.copy(type = "OCRText", resource = "", text = "Settings", ocr = true)
        val first = ids.assign("form/1", listOf(line)).keys.single()
        val close = line.copy(x = 58, y = 78)
        assertTrue(first.startsWith("t"))
        assertEquals(first, ids.assign("form/1", listOf(close)).keys.single())
        val moved = close.copy(x = 85)
        val next = ids.assign("form/1", listOf(moved)).keys.single()
        assertNotEquals(first, next)
        ids.assign("form/1", emptyList())
        assertNotEquals(next, ids.assign("form/1", listOf(moved)).keys.single())
    }

    @Test fun onlyAccessibilityLabelsCountTowardTheOcrThreshold() {
        val icon = item.copy(text = "", description = "")
        val line = item.copy(ocr = true)
        val sparse = listOf(item, icon, line)
        val dense = (1..OCR_SPARSE_TEXT_COUNT).map { item.copy(text = it.toString()) }
        assertTrue(needsScreenOcr(sparse))
        assertFalse(needsScreenOcr(sparse, option = false))
        assertFalse(needsScreenOcr(dense))
        assertTrue(needsScreenOcr(dense, option = true))
    }

    @Test fun progressResetsConsecutiveMisses() {
        val guard = ActionGuard()
        repeat(2) { guard.record(false) }
        guard.record(true)
        repeat(2) { guard.record(false) }
        assertFalse(guard.stopped)
        guard.record(false)
        assertTrue(guard.stopped)
    }
}
