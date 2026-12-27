package com.aslan.assistant.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebResearchEngineTest {
    @Test
    fun parsesDuckDuckGoHtmlAndStripsScripts() {
        val html = """
            <html>
            <head><style>.x{color:red}</style><script>alert(1)</script></head>
            <body>
              <div class="result">
                <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fhaber&amp;rut=1">Güncel <b>Haber</b> Başlığı</a>
                <a class="result__snippet">Bu bir <b>test</b> özetidir &amp; doğrulama.</a>
              </div>
            </body>
            </html>
        """.trimIndent()

        val hits = WebResearchEngine.parseDuckDuckGoHtml(html)
        assertEquals(1, hits.size)
        assertEquals("Güncel Haber Başlığı", hits[0].title)
        assertEquals("https://example.com/haber", hits[0].url)
        assertEquals("Bu bir test özetidir & doğrulama.", hits[0].snippet)

        val cleaned = WebResearchEngine.stripHtml(html)
        assertFalse(cleaned.contains("alert(1)"))
        assertTrue(cleaned.contains("Güncel Haber Başlığı"))
    }

    @Test
    fun detectsResearchQueriesAccurately() {
        assertTrue(WebResearchEngine.looksLikeResearchQuery("Bugün dolar kaç lira araştır"))
        assertTrue(WebResearchEngine.looksLikeResearchQuery("Kuantum bilgisayar nedir özetle"))
        assertFalse(WebResearchEngine.looksLikeResearchQuery("Merhaba nasılsın"))
    }
}
