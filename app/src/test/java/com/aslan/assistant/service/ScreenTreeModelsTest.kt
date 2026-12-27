package com.aslan.assistant.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTreeModelsTest {
    @Test
    fun passwordTextIsNeverExposedInCompactOutput() {
        val pwdNode = ScreenNode(
            id = 1,
            className = "android.widget.EditText",
            viewId = "password_input",
            text = "SuperSecret123!",
            contentDescription = "Parola",
            isClickable = true,
            isLongClickable = false,
            isScrollable = false,
            isEditable = true,
            isCheckable = false,
            isChecked = false,
            isFocused = true,
            isPassword = true,
            isEnabled = true,
            bounds = ScreenBounds(10, 20, 400, 100)
        )
        val line = CompactScreenFormatter.formatNodeLine(pwdNode)
        assertFalse(line.contains("SuperSecret123!"))
        assertTrue(line.contains(CompactScreenFormatter.PASSWORD_REDACTED_PLACEHOLDER))
        assertTrue(line.contains("pwd"))
    }

    @Test
    fun longTextIsTruncatedAndPipesSanitized() {
        val longText = "A".repeat(150) + "|line2\nline3"
        val safe = CompactScreenFormatter.sanitizeField(longText, 110, isPassword = false)
        assertEquals(110, safe.length)
        assertTrue(safe.endsWith("…"))
        assertFalse(safe.contains('|'))
        assertFalse(safe.contains('\n'))
    }

    @Test
    fun stuckDetectorFlagsThirdRepeatedUnchangedAction() {
        val detector = StuckDetector(repeatThreshold = 3)
        val s1 = detector.record("click:5", "hashA", "hashA")
        assertFalse(s1.screenChanged)
        assertFalse(s1.isStuck)

        val s2 = detector.record("click:5", "hashA", "hashA")
        assertFalse(s2.isStuck)

        val s3 = detector.record("click:5", "hashA", "hashA")
        assertTrue(s3.isStuck)

        val s4 = detector.record("click:6", "hashA", "hashB")
        assertTrue(s4.screenChanged)
        assertFalse(s4.isStuck)
    }

    @Test
    fun deltaFormatterEmitsOnlyChangedNodesWhenMinorUpdate() {
        val baseNodes = (1..6).map { i ->
            ScreenNode(
                id = i,
                className = "android.widget.TextView",
                viewId = null,
                text = "Item $i",
                contentDescription = null,
                isClickable = true,
                isLongClickable = false,
                isScrollable = false,
                isEditable = false,
                isCheckable = false,
                isChecked = false,
                isFocused = false,
                isPassword = false,
                isEnabled = true,
                bounds = ScreenBounds(0, i * 50, 300, (i + 1) * 50)
            )
        }
        val prev = ScreenSnapshot(
            capturedAtMs = 1L,
            packageName = "com.example",
            status = ScreenReadStatus.OK,
            nodes = baseNodes,
            compactText = CompactScreenFormatter.formatTree(baseNodes),
            screenHash = CompactScreenFormatter.computeHash("com.example", baseNodes),
            hasPasswordFields = false
        )
        val updatedNodes = baseNodes.dropLast(1) + baseNodes.last().copy(text = "Item 6 Updated")
        val curr = ScreenSnapshot(
            capturedAtMs = 2L,
            packageName = "com.example",
            status = ScreenReadStatus.OK,
            nodes = updatedNodes,
            compactText = CompactScreenFormatter.formatTree(updatedNodes),
            screenHash = CompactScreenFormatter.computeHash("com.example", updatedNodes),
            hasPasswordFields = false
        )
        assertNotEquals(prev.screenHash, curr.screenHash)
        val delta = CompactScreenFormatter.formatDeltaOrFull(prev, curr)
        assertTrue(delta.contains("Item 6 Updated"))
        assertFalse(delta.contains("Item 1"))
    }
}
