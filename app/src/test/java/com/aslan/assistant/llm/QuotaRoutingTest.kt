package com.aslan.assistant.llm

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking

class QuotaRoutingTest {
    private val picks = publicBackups.take(3).map { JobModel(it, it.defaultModel) }
    private val calls = mutableListOf<JobModel>()
    private val request = LlmRequest("", emptyList())
    private fun mock(pick: JobModel, code: Int) = object : LlmProvider {
        override val providerName = pick.provider.name
        override suspend fun complete(request: LlmRequest): LlmResponse {
            calls.add(pick)
            if (code != 200) throw LlmHttpException(code, "test")
            return LlmResponse("ok", providerName, pick.model, 1)
        }
        override suspend fun testConnection() = error("unused")
        override suspend fun fetchModels() = emptyList<ModelInfo>()
    }

    @Test fun resumesOnlyAfterCooldown() = runBlocking {
        var time = 0L
        val router = QuotaRouting(mock(picks.first(), 429), picks, Cooldowns { time }, { true }) {
            mock(it, if (it == picks[1]) 503 else 200)
        }
        router.complete(request)
        router.complete(request)
        assertEquals(picks + picks.last(), calls)
        time = 60001
        calls.clear()
        router.complete(request)
        assertEquals(picks, calls)
    }

    @Test fun noAuthOrMalformedInputFallback() = runBlocking {
        for (status in listOf(400, 401, 403, 404)) {
            calls.clear()
            val router = QuotaRouting(mock(picks.first(), status), picks, Cooldowns(), { true }) { mock(it, 200) }
            val error = runCatching { router.complete(request) }.exceptionOrNull()
            assertEquals(status, (error as LlmHttpException).statusCode)
            assertEquals(picks.take(1), calls)
        }
    }

    @Test fun imagesSkipTextOnlyBackups() = runBlocking {
        val router = QuotaRouting(mock(picks.first(), 429), picks, Cooldowns(), { it == picks.last() }) { mock(it, 200) }
        router.complete(request.copy(screenshotJpegBytes = byteArrayOf(1)))
        assertEquals(listOf(picks.last()), calls)
    }

    @Test fun respectsAccountChoiceAndLocalIsolation() {
        val config = LlmSettings(activeProvider = ProviderType.GEMINI, autoRoute = true, backupOrder =
            listOf(ProviderType.GEMINI, ProviderType.KILO, ProviderType.OPENROUTER, ProviderType.KILO))
        assertEquals(2, config.routeList { false }.size)
        val private = config.copy(onlyUseOwnApiKey = true).routeList { true }
        assertEquals(listOf(ProviderType.GEMINI, ProviderType.OPENROUTER), private.map { it.provider })
        assertEquals("openrouter/free", private.last().model)
        assertEquals(1, config.copy(activeProvider = ProviderType.OPENCODE_LOCAL).routeList { true }.size)
        assertEquals(1, config.copy(autoRoute = false).routeList { true }.size)
    }

    @Test fun removedFreeModelFallsBackToFreePool() = runBlocking {
        val router = ProviderType.OPENROUTER
        val routes = LlmSettings(activeProvider = router, selectedModels = mapOf(router.name to "a/b:free")).routeList { true }
        val provider = QuotaRouting(mock(routes.first(), 404), routes, Cooldowns(), { true }) { mock(it, 200) }
        assertEquals("openrouter/free", provider.complete(request).modelUsed)
    }

    @Test fun imageRejectionTriesTheNextVisionModelWithoutBlockingText() = runBlocking {
        for (status in listOf(400, 404, 413, 415, 422)) {
            calls.clear()
            val provider = QuotaRouting(mock(picks.first(), status), picks, Cooldowns(), { it != picks[1] }) { mock(it, 200) }
            provider.complete(request.copy(screenshotJpegBytes = byteArrayOf(1)))
            assertEquals(listOf(picks.first(), picks.last()), calls)
            assertEquals(status, (runCatching { provider.complete(request) }.exceptionOrNull() as LlmHttpException).statusCode)
        }
    }

    @Test fun noImagesSentIfNoCompatibleRoute() = runBlocking {
        val provider = QuotaRouting(mock(picks.first(), 200), picks, Cooldowns(), { false }) { mock(it, 200) }
        val result = runCatching { provider.complete(request.copy(screenshotJpegBytes = byteArrayOf(1))) }
        assertEquals(415, (result.exceptionOrNull() as LlmHttpException).statusCode)
        assertTrue(calls.isEmpty())
    }

    @Test fun allVisionFailuresReportModelsAndCodes() = runBlocking {
        val provider = QuotaRouting(mock(picks.first(), 415), picks, Cooldowns(), { true }) { mock(it, 422) }
        val error = runCatching { provider.complete(request.copy(screenshotJpegBytes = byteArrayOf(1))) }.exceptionOrNull()!!
        assertEquals(picks, calls)
        assertTrue(error.message!!.contains("415") && error.message!!.contains("422"))
    }

    @Test fun onlyPermittedFreeVisionChoicesAreAdded() {
        val pick = JobModel(ProviderType.OPENROUTER, "openrouter/free")
        val options = imageChoices(listOf(pick)) {
            listOf(ModelInfo("paid", supportsVision = true), ModelInfo("text:free"),
                ModelInfo("yes:free", supportsVision = true), ModelInfo("preview:free", supportsVision = true, isPreviewCatalog = true))
        }
        assertEquals(listOf("openrouter/free", "yes:free"), options.map { it.model })
        assertFalse(picks.first().acceptsImage(emptyList()))
        assertFalse(picks[1].acceptsImage(emptyList()))
        assertTrue(picks.last().acceptsImage(emptyList()))
        assertTrue(imageChoices(listOf(picks.last())) { emptyList() }.all { it.provider == ProviderType.OVH })
    }
}
