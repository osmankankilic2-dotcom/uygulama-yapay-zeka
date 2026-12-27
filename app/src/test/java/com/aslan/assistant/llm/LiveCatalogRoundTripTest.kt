package com.aslan.assistant.llm

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import org.junit.Assert.*
import org.junit.Test

class LiveCatalogRoundTripTest {
    @Test fun refreshActuallyRequeriesCustomEndpointAndUsesItsSelectedModel() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        var calls = 0
        var prompt = ""
        server.createContext("/") { ex ->
            val valid = ex.requestHeaders.getFirst("Authorization") == "Bearer demo"
            val path = ex.requestURI.path
            val code = if (!valid) 401 else if (path in setOf("/demo/v1/models","/demo/v1/chat/completions")) 200 else 404
            val response = when {
                code != 200 -> """{"error":"no"}"""
                path.endsWith("/models") -> """{"data":[{"id":"live-${++calls}","type":"llm"}]}"""
                else -> {
                    prompt = ex.requestBody.bufferedReader().readText()
                    """{"choices":[{"message":{"content":"Merhaba","reasoning_content":"ignored"}}]}"""
                }
            }.toByteArray()
            ex.sendResponseHeaders(code,response.size.toLong())
            ex.responseBody.use { it.write(response) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/demo/v1/chat/completions"
            val client = OpenAiCompatibleProvider("Test",url,"live-2",{"Authorization: Bearer demo"})
            assertEquals("live-1",client.fetchModels().single().id)
            assertEquals("live-2",client.fetchModels().single().id)
            val answer = client.complete(LlmRequest("Türkçe",listOf(LlmMessage("user","Merhaba"))))
            assertEquals("Merhaba",answer.content)
            assertTrue(prompt.contains("live-2"))
            val invalid = OpenAiCompatibleProvider("Test",url,"foo",{"invalid"})
            val failure = runCatching { invalid.fetchModels() }.exceptionOrNull()
            assertEquals(401,(failure as LlmHttpException).statusCode)
        } finally { server.stop(0) }
    }
}
