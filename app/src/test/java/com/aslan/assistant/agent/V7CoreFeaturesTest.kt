package com.aslan.assistant.agent

import com.aslan.assistant.llm.GeminiProvider
import com.aslan.assistant.llm.GeminiThinkingStrategy
import com.aslan.assistant.llm.LlmMessage
import com.aslan.assistant.llm.LlmRequest
import com.aslan.assistant.llm.ModelCatalogSorter
import com.aslan.assistant.llm.ModelInfo
import com.aslan.assistant.llm.OpenAiCompatibleProvider
import com.aslan.assistant.service.CompactScreenFormatter
import com.aslan.assistant.service.GoogleOAuthManager
import com.aslan.assistant.service.GoogleOAuthScopeSelection
import com.aslan.assistant.service.ScreenBounds
import com.aslan.assistant.service.ScreenNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V7CoreFeaturesTest {

    @Test
    fun newestFirstSorterRanksGemini4AndHeliumAboveLegacy25() {
        val list = listOf(
            ModelInfo(id = "gemini-1.5-flash"),
            ModelInfo(id = "gemini-2.5-flash"),
            ModelInfo(id = "gemini-3.8-flash"),
            ModelInfo(id = "gemini-4-neon"),
            ModelInfo(id = "gemini-helium")
        )
        val sorted = ModelCatalogSorter.sortNewestFirst(list)
        assertEquals("gemini-helium", sorted[0].id)
        assertEquals("gemini-4-neon", sorted[1].id)
        assertEquals("gemini-3.8-flash", sorted[2].id)
        assertEquals("gemini-2.5-flash", sorted[3].id)
    }

    @Test
    fun geminiStrategiesUseThinkingLevelFor3And4AndBudgetZeroFor25Flash() {
        assertEquals(
            GeminiThinkingStrategy.LEVEL_MINIMAL,
            GeminiProvider.initialStrategiesFor("gemini-3.8-flash").first()
        )
        assertEquals(
            GeminiThinkingStrategy.LEVEL_LOW,
            GeminiProvider.initialStrategiesFor("gemini-4-neon").first()
        )
        assertEquals(
            GeminiThinkingStrategy.LEVEL_LOW,
            GeminiProvider.initialStrategiesFor("gemini-helium").first()
        )
        assertEquals(
            GeminiThinkingStrategy.BUDGET_ZERO,
            GeminiProvider.initialStrategiesFor("gemini-2.5-flash").first()
        )

        val provider = GeminiProvider("gemini-4-neon") { "dummy" }
        val payload = provider.buildGeneratePayload(
            request = LlmRequest(
                systemPrompt = "sys",
                messages = listOf(LlmMessage("user", "hi")),
                fastMode = true,
                expectJsonObject = true
            ),
            thinkingStrategy = GeminiThinkingStrategy.LEVEL_LOW,
            includeJsonMime = true
        )
        assertTrue(payload.contains("\"thinkingLevel\":\"low\""))
        assertTrue(payload.contains("\"responseMimeType\":\"application/json\""))
    }

    @Test
    fun geminiParserKeepsNewGenerationsAndExcludesEmbeddings() {
        val raw = """
            {
              "models": [
                {"name":"models/gemini-2.5-flash","displayName":"Gemini 2.5 Flash","supportedGenerationMethods":["generateContent"]},
                {"name":"models/gemini-4-neon","displayName":"Gemini 4 Neon","supportedGenerationMethods":["generateContent"]},
                {"name":"models/gemini-helium","displayName":"Gemini Helium","supportedGenerationMethods":["generateContent"]},
                {"name":"models/text-embedding-004","displayName":"Embedding","supportedGenerationMethods":["embedContent"]},
                {"name":"models/gemini-3-live-audio","displayName":"Live Audio","supportedGenerationMethods":["bidiGenerateContent"]}
              ]
            }
        """.trimIndent()
        val models = GeminiProvider.parseGeminiModelsJson(raw)
        val ids = models.map { it.id }
        assertTrue("gemini-4-neon" in ids)
        assertTrue("gemini-helium" in ids)
        assertTrue("gemini-3-live-audio" in ids)
        assertFalse("text-embedding-004" in ids)
        assertEquals("gemini-helium", ids.first())
    }

    @Test
    fun openAiCatalogParserDropsBatchAndDetectsZeroPriceFree() {
        val raw = """
            {
              "data": [
                {"id":"google/gemini-helium","created":1797612338,"pricing":{"prompt":"0.000001","completion":"0.000002"}},
                {"id":"google/gemini-helium:batch","created":1797612338,"pricing":{"prompt":"0.000001","completion":"0.000002"}},
                {"id":"~google/gemini-helium-latest","created":1797612338},
                {"id":"google/gemma-4-31b-it:free","created":1797500000,"pricing":{"prompt":"0","completion":"0"}}
              ]
            }
        """.trimIndent()
        val p = OpenAiCompatibleProvider("OpenRouter", "https://openrouter.ai/api/v1", "m", { null })
        val parsed = p.parseModelsJson(raw)
        assertEquals(2, parsed.size)
        assertEquals("google/gemini-helium", parsed[0].id)
        assertEquals("google/gemma-4-31b-it:free", parsed[1].id)
        assertTrue(parsed[1].isFreeTier)
        assertFalse(parsed[0].isFreeTier)
    }

    @Test
    fun googleOAuthPkceUrlAndCallbackParsingWork() {
        val verifier = GoogleOAuthManager.generateCodeVerifier()
        val challenge = GoogleOAuthManager.computePkceS256Challenge(verifier)
        assertTrue(verifier.length >= 43)
        assertEquals(43, challenge.length)
        assertFalse(challenge.contains("="))

        val scopes = GoogleOAuthManager.buildScopeList(
            GoogleOAuthScopeSelection(youtube = true, drive = true, gmail = true, photos = true)
        )
        assertTrue(scopes.contains("youtube"))
        assertTrue(scopes.contains("drive.file"))
        assertTrue(scopes.contains("gmail.modify"))
        assertTrue(scopes.contains("photospicker"))

        val url = GoogleOAuthManager.buildAuthorizationUrl(
            clientId = "123.apps.googleusercontent.com",
            redirectUri = "http://127.0.0.1:45678/oauth2callback",
            codeChallenge = challenge,
            state = "st123",
            scopeString = scopes,
            loginHintEmail = "user@gmail.com"
        )
        assertTrue(url.contains("code_challenge_method=S256"))
        assertTrue(url.contains("access_type=offline"))
        assertTrue(url.contains("login_hint=user%40gmail.com"))

        val parsed = GoogleOAuthManager.parseCallbackQuery("GET /oauth2callback?code=abc123&state=st123 HTTP/1.1")
        assertEquals("abc123", parsed["code"])
        assertEquals("st123", parsed["state"])
    }

    @Test
    fun speculativePreExecutorDetectsSafeAppLaunchesAndSkipsScheduledRules() {
        assertEquals("WhatsApp", SpeculativePreExecutor.detectSafeAppPreLaunch("WhatsApp'ta Ahmet'e"))
        assertEquals("YouTube", SpeculativePreExecutor.detectSafeAppPreLaunch("YouTube'da komik videolar"))
        assertEquals("Google Drive", SpeculativePreExecutor.detectSafeAppPreLaunch("Google Drive'ı aç"))
        assertEquals("Google Fotoğraflar", SpeculativePreExecutor.detectSafeAppPreLaunch("Fotoğrafları aç"))
        assertNull(SpeculativePreExecutor.detectSafeAppPreLaunch("Saat 22:00'de WhatsApp'ı aç"))
        assertNull(SpeculativePreExecutor.detectSafeAppPreLaunch("İşe geldiğimde sessize al"))
    }

    @Test
    fun naturalTurkishScheduleParserHandlesPeriodsHalfHoursAndRelativeTime() {
        val evening = FastCommandRouter.parseNaturalTurkishSchedule("Akşam 10'da telefonu sessize al")
        assertNotNull(evening)
        assertEquals(22, evening!!.hour)
        assertEquals(0, evening.minute)

        val halfMorning = FastCommandRouter.parseNaturalTurkishSchedule("Her gün sabah 8 buçukta sesi normale al")
        assertNotNull(halfMorning)
        assertEquals(8, halfMorning!!.hour)
        assertEquals(30, halfMorning.minute)
        assertTrue(halfMorning.repeatDaily)

        val relative = FastCommandRouter.parseNaturalTurkishSchedule("15 dakika sonra bana ilacı hatırlat", nowHour = 23, nowMinute = 50)
        assertNotNull(relative)
        assertEquals(0, relative!!.hour)
        assertEquals(5, relative.minute)

        assertNull(FastCommandRouter.parseNaturalTurkishSchedule("Saat 07:30'a alarm kur"))
    }

    @Test
    fun jsonActionParserSupportsNativeToolsAndTypeSubmit() {
        val routineRes = JsonActionParser.parse(
            """{"thought":"Kural kur","action":"schedule_routine","time":"22:00","routine_action":"silent","text":"Gece sessiz","repeat_daily":true}"""
        )
        assertTrue(routineRes is ActionParseResult.Success)
        val dec = (routineRes as ActionParseResult.Success).decision
        assertEquals("schedule_routine", dec.action)
        assertEquals("22:00", dec.time)
        assertEquals("silent", dec.routineAction)
        assertTrue(dec.repeatDaily)

        val typeRes = JsonActionParser.parse(
            """{"thought":"Ara","action":"type","node_id":5,"text":"Aslan","submit":true}"""
        )
        assertTrue(typeRes is ActionParseResult.Success)
        assertTrue((typeRes as ActionParseResult.Success).decision.submit)

        val googleRes = JsonActionParser.parse(
            """{"thought":"Drive listele","action":"google_tool","text":"drive_list"}"""
        )
        assertTrue(googleRes is ActionParseResult.Success)
        assertEquals("google_tool", (googleRes as ActionParseResult.Success).decision.action)
    }

    @Test
    fun screenFormatterIncludesHintAndRidWhileRedactingPasswords() {
        val editNode = ScreenNode(
            id = 4,
            className = "android.widget.EditText",
            viewId = "search_src_text",
            text = null,
            contentDescription = null,
            isClickable = true,
            isLongClickable = false,
            isScrollable = false,
            isEditable = true,
            isCheckable = false,
            isChecked = false,
            isFocused = false,
            isPassword = false,
            isEnabled = true,
            bounds = ScreenBounds(0, 0, 400, 100),
            hintText = "YouTube'da ara"
        )
        val line = CompactScreenFormatter.formatNodeLine(editNode)
        assertTrue(line.contains("[hint:YouTube'da ara]"))
        assertTrue(line.contains("rid=search_src_text"))

        val pwdNode = editNode.copy(id = 5, text = "secret123", isPassword = true, hintText = "Şifre")
        val pwdLine = CompactScreenFormatter.formatNodeLine(pwdNode)
        assertTrue(pwdLine.contains(CompactScreenFormatter.PASSWORD_REDACTED_PLACEHOLDER))
        assertFalse(pwdLine.contains("secret123"))
    }
}
