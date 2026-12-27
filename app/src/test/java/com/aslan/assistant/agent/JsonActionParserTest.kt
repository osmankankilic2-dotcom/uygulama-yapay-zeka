package com.aslan.assistant.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonActionParserTest {
    @Test
    fun parsesCleanJsonDirectly() {
        val raw = """{"thought":"Open Settings","action":"open_app","app":"Settings"}"""
        val res = JsonActionParser.parse(raw)
        assertTrue(res is ActionParseResult.Success)
        val ok = res as ActionParseResult.Success
        assertFalse(ok.wasRepaired)
        assertEquals("open_app", ok.decision.action)
        assertEquals("Settings", ok.decision.app)
    }

    @Test
    fun repairsMarkdownFencesTrailingCommaAndStringNodeId() {
        val raw = """
            Sure, here is the next step:
            ```json
            {"thought": "Tap Wi-Fi", "action": "click", "node_id": "14",}
            ```
        """.trimIndent()
        val res = JsonActionParser.parse(raw)
        assertTrue(res is ActionParseResult.Success)
        val ok = res as ActionParseResult.Success
        assertTrue(ok.wasRepaired)
        assertEquals("click", ok.decision.action)
        assertEquals(14, ok.decision.nodeId)
    }

    @Test
    fun rejectsUnknownActionOrNonJson() {
        val bad1 = JsonActionParser.parse("""{"action":"destroy_phone"}""")
        assertTrue(bad1 is ActionParseResult.Failure)

        val bad2 = JsonActionParser.parse("Üzgünüm bunu yapamam.")
        assertTrue(bad2 is ActionParseResult.Failure)
    }

    @Test
    fun parsesWebSearchAndClearNotificationsActions() {
        val ws = JsonActionParser.parse("""{"thought":"Search news","action":"web_search","query":"Türkiye hava durumu"}""")
        assertTrue(ws is ActionParseResult.Success)
        val wsOk = ws as ActionParseResult.Success
        assertEquals("web_search", wsOk.decision.action)
        assertEquals("Türkiye hava durumu", wsOk.decision.query)

        val cn = JsonActionParser.parse("""{"thought":"Clear shade","action":"clear_notifications"}""")
        assertTrue(cn is ActionParseResult.Success)
        assertEquals("clear_notifications", (cn as ActionParseResult.Success).decision.action)
    }

    @Test
    fun parsesBatchStepsAndCapsAtSixActions() {
        val raw = """
            {
              "thought": "Type query and search fast",
              "action": "batch",
              "steps": [
                {"action": "click", "node_id": 4},
                {"action": "type", "node_id": 4, "text": "Aslan"},
                {"action": "click", "node_id": 9},
                {"action": "wait"},
                {"action": "back"},
                {"action": "home"},
                {"action": "recents"}
              ]
            }
        """.trimIndent()
        val res = JsonActionParser.parse(raw)
        assertTrue(res is ActionParseResult.Success)
        val ok = res as ActionParseResult.Success
        assertEquals("batch", ok.decision.action)
        assertEquals(6, ok.decision.steps.size)
        assertEquals("type", ok.decision.steps[1].action)
        assertEquals("Aslan", ok.decision.steps[1].text)
    }

    @Test
    fun parsesImplicitBatchWhenStepsPresentWithoutTopAction() {
        val raw = """{"thought":"Fast fill","steps":[{"action":"click","node_id":2},{"action":"type","node_id":2,"text":"Selam"}]}"""
        val res = JsonActionParser.parse(raw)
        assertTrue(res is ActionParseResult.Success)
        val ok = res as ActionParseResult.Success
        assertEquals("batch", ok.decision.action)
        assertEquals(2, ok.decision.steps.size)
    }
}
