package com.aslan.assistant.agent

import com.aslan.assistant.llm.OpenAiCompatibleProvider
import com.aslan.assistant.llm.OpenCodeServerProvider
import com.aslan.assistant.llm.ProviderType
import com.aslan.assistant.service.AslanTerminalEngine
import com.aslan.assistant.service.ChatAttachmentExporter
import com.aslan.assistant.service.ScreenBounds
import com.aslan.assistant.service.ScreenNode
import com.aslan.assistant.service.ScreenReadStatus
import com.aslan.assistant.service.ScreenSnapshot
import com.aslan.assistant.trigger.TriggerSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class V8CoreFeaturesTest {

    private fun testNode(
        id: Int,
        className: String = "View",
        viewId: String? = null,
        text: String? = null,
        contentDescription: String? = null,
        hintText: String? = null,
        isClickable: Boolean = false,
        isEditable: Boolean = false,
        isPassword: Boolean = false
    ) = ScreenNode(
        id = id,
        className = className,
        viewId = viewId,
        text = text,
        contentDescription = contentDescription,
        isClickable = isClickable,
        isLongClickable = false,
        isScrollable = false,
        isEditable = isEditable,
        isCheckable = false,
        isChecked = false,
        isFocused = false,
        isPassword = isPassword,
        isEnabled = true,
        bounds = ScreenBounds(0, 0, 100, 50),
        hintText = hintText
    )

    @Before
    fun setup() {
        SkillMemoryEngine.resetForUnitTests()
    }

    @Test
    fun skillMemoryLearnsParameterizedWorkflowAndReplaysWithNewArg() {
        val snap = ScreenSnapshot(
            capturedAtMs = 1L,
            packageName = "com.example.shop",
            status = ScreenReadStatus.OK,
            nodes = listOf(
                testNode(id = 3, className = "EditText", contentDescription = "Ürün ara", hintText = "Ara", viewId = "search_input", isEditable = true, isClickable = true),
                testNode(id = 5, className = "Button", text = "Ara", viewId = "search_btn", isClickable = true)
            ),
            compactText = "",
            screenHash = "h1",
            hasPasswordFields = false
        )
        val recorded = listOf(
            RecordedExecutionStep(
                decision = AgentDecision(action = "open_app", app = "Trendyol"),
                beforeSnapshot = snap.copy(packageName = "com.example.launcher"),
                targetNode = null,
                succeeded = true
            ),
            RecordedExecutionStep(
                decision = AgentDecision(action = "type", nodeId = 3, text = "kulaklık", submit = true),
                beforeSnapshot = snap,
                targetNode = snap.nodes[0],
                succeeded = true
            )
        )

        val learned = SkillMemoryEngine.learnFromCompletedRun("Trendyol'da kulaklık ara", recorded)
        assertNotNull(learned)
        assertTrue(learned!!.intentTemplate.contains("{{ARG1}}"))
        assertEquals("com.example.shop", learned.targetAppPackage)
        assertNotNull(SkillMemoryEngine.matchSkill("Lütfen Trendyol’da spor ayakkabı ara"))

        // Replay match on a DIFFERENT product query without any LLM call!
        val match = SkillMemoryEngine.matchSkill("Trendyol'da spor ayakkabı ara")
        assertNotNull(match)
        assertEquals("spor ayakkabı", match!!.boundArgs["ARG1"])
        assertEquals("spor ayakkabı", SkillMemoryEngine.substituteSlots("{{ARG1}}", match.boundArgs))

        // App landmark memory also recorded for first-run acceleration!
        val hint = SkillMemoryEngine.buildAppMemoryHint("com.example.shop")
        assertNotNull(hint)
        assertTrue(hint!!.contains("search_input"))
    }

    @Test
    fun builtInPlaybookMatchesInstagramSearchWithOriginalCasing() {
        val match = SkillMemoryEngine.matchSkill("Instagram'da Doğa Videoları ara")
        assertNotNull(match)
        assertEquals("Doğa Videoları", match!!.boundArgs["ARG1"])
    }

    @Test
    fun selectorMatcherPrefersExactViewIdAndSkipsPasswords() {
        val nodes = listOf(
            testNode(id = 1, className = "EditText", contentDescription = "Ara", viewId = "pwd_field", isPassword = true, isEditable = true),
            testNode(id = 2, className = "EditText", contentDescription = "Ara", viewId = "action_bar_search_edit_text", isEditable = true)
        )
        val best = SkillMemoryEngine.findBestNodeForSelector(
            nodes,
            LearnedUiSelector(viewId = "action_bar_search_edit_text", isEditable = true)
        )
        assertNotNull(best)
        assertEquals(2, best!!.id)
    }

    @Test
    fun openCodeZenModelParserDetectsDeepSeekVisionAndFreeModels() {
        val sample = """
            {
              "object": "list",
              "data": [
                {
                  "id": "mimo-v2.6-flash-free",
                  "name": "MiMo-V2.6-Flash Free",
                  "type": "chat",
                  "release_date": "2026-09-22",
                  "modalities": { "input": ["text", "image/jpeg", "audio/wav"], "output": ["text"] },
                  "cost": { "text": { "input": { "price": 0 }, "output": { "price": 0 } } },
                  "recommended_api": "chat-completions"
                },
                {
                  "id": "deepseek-v4.1-flash-ultra-fast",
                  "name": "DeepSeek V4.1 Flash Ultra Fast",
                  "type": "chat",
                  "release_date": "2026-12-14",
                  "modalities": { "input": ["text", "image/png"], "output": ["text"] },
                  "cost": { "text": { "input": { "price": 0.15 }, "output": { "price": 0.6 } } },
                  "recommended_api": "chat-completions"
                },
                {
                  "id": "text-embedding-3-small",
                  "type": "embedding",
                  "recommended_api": "embeddings"
                }
              ]
            }
        """.trimIndent()
        val provider = OpenAiCompatibleProvider("OpenCode Zen", ProviderType.OPENCODE_ZEN.defaultBaseUrl, "", { null })
        val models = provider.parseModelsJson(sample)
        assertEquals(2, models.size)
        val deepseek = models.first { it.id == "deepseek-v4.1-flash-ultra-fast" }
        val mimo = models.first { it.id == "mimo-v2.6-flash-free" }
        assertTrue(deepseek.supportsVision)
        assertFalse(deepseek.isFreeTier)
        assertTrue(mimo.supportsVision)
        assertTrue(mimo.supportsAudioInput)
        assertTrue(mimo.isFreeTier)
    }

    @Test
    fun openCodeServerParsesReplyAndProvidersJson() {
        val replyJson = """{"parts":[{"type":"reasoning","text":"..."},{"type":"text","text":"Merhaba Aslan!"}]}"""
        assertEquals("Merhaba Aslan!", OpenCodeServerProvider.extractOpenCodeReplyText(replyJson))

        val provJson = """
            {
              "providers": [
                {
                  "id": "opencode",
                  "models": {
                    "mimo-v2.6-flash-free": { "name": "MiMo Free", "attachment": true, "cost": { "input": 0 } }
                  }
                }
              ]
            }
        """.trimIndent()
        val parsed = OpenCodeServerProvider.parseOpenCodeProvidersJson(provJson)
        assertEquals(1, parsed.size)
        assertEquals("opencode/mimo-v2.6-flash-free", parsed[0].id)
        assertTrue(parsed[0].supportsVision)
        assertTrue(parsed[0].isFreeTier)
    }

    @Test
    fun granularTerminalAndScreenPermissionsWorkIndependently() {
        val askEvery = SecuritySettings(
            screenControlPermissionLevel = ControlPermissionLevel.ASK_EVERY_STEP,
            terminalPermissionLevel = ControlPermissionLevel.ASK_EVERY_STEP
        )
        assertNotNull(RiskGuard.checkTerminalConfirmationNeeded("ls -la", askEvery))
        // ASK_EVERY_STEP must still prompt even if sessionConfirmedCategories contains the command key
        assertNotNull(RiskGuard.checkTerminalConfirmationNeeded("ls /tmp", askEvery, setOf("term:ls")))

        val criticalOnly = SecuritySettings(
            terminalPermissionLevel = ControlPermissionLevel.CRITICAL_ONLY
        )
        assertNull(RiskGuard.checkTerminalConfirmationNeeded("ls -la", criticalOnly))
        assertNotNull(RiskGuard.checkTerminalConfirmationNeeded("apt install -y python3", criticalOnly))
        assertNull(RiskGuard.checkTerminalConfirmationNeeded("apt install -y python3", criticalOnly, setOf("term:apt")))

        val fullAuto = SecuritySettings(
            terminalPermissionLevel = ControlPermissionLevel.FULL_AUTONOMOUS
        )
        assertNull(RiskGuard.checkTerminalConfirmationNeeded("apt install -y python3", fullAuto))

        // Hard safety block ALWAYS blocks destructive root wipe commands
        assertTrue(AslanTerminalEngine.isHardBlockedCommand("rm -rf /"))
        assertFalse(AslanTerminalEngine.isHardBlockedCommand("ls -la"))
    }

    @Test
    fun jsonParserSupportsRunTerminalFinishMessageAndSixStepBatch() {
        val termRes = JsonActionParser.parse(
            """{"thought":"Sistem bilgisi","action":"run_terminal","text":"sysinfo","direction":"shell","finish_message":"Sistem bilgisi alındı."}"""
        )
        assertTrue(termRes is ActionParseResult.Success)
        val d = (termRes as ActionParseResult.Success).decision
        assertEquals("run_terminal", d.action)
        assertEquals("sysinfo", d.text)
        assertEquals("Sistem bilgisi alındı.", d.finishMessage)

        val batchRes = JsonActionParser.parse(
            """{"thought":"6 adım","action":"batch","finish_message":"Tamam","steps":[
                {"action":"click","node_id":1},{"action":"click","node_id":2},
                {"action":"click","node_id":3},{"action":"click","node_id":4},
                {"action":"click","node_id":5},{"action":"click","node_id":6},
                {"action":"click","node_id":7}
            ]}"""
        )
        assertTrue(batchRes is ActionParseResult.Success)
        val b = (batchRes as ActionParseResult.Success).decision
        assertEquals(6, b.steps.size)
        assertEquals("Tamam", b.finishMessage)
    }

    @Test
    fun chatAttachmentExporterExtractsHtmlAndPythonDeliverables() {
        val msg = """
            İşte hazır sayfa:
            ```html
            <!DOCTYPE html>
            <html><body><h1>Merhaba</h1></body></html>
            ```
            Ve betik:
            ```python
            print("Aslan")
            ```
        """.trimIndent()
        val files = ChatAttachmentExporter.extractCodeDeliverables(msg)
        assertEquals(2, files.size)
        assertEquals("aslan_dosya.html", files[0].suggestedFileName)
        assertEquals("text/html", files[0].mimeType)
        assertEquals("aslan_dosya_2.py", files[1].suggestedFileName)
    }

    @Test
    fun fastVoiceDefaultsDisableBlockingStartupTtsAndDetectInstantCommands() {
        assertFalse(TriggerSettings().startupSpeakListening)
        assertTrue(FastCommandRouter.isInstantSelfContainedCommand("Feneri aç"))
        assertTrue(FastCommandRouter.isInstantSelfContainedCommand("Taksim'e yol tarifi"))
        assertTrue(FastCommandRouter.isInstantSelfContainedCommand("Google'da hava durumu ara"))
        assertTrue(FastCommandRouter.isInstantSelfContainedCommand("Spotify'da Tarkan çal"))
    }
}
