package com.aslan.assistant.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleWorkspaceToolsTest {
    @Test
    fun parsesYouTubeChannelStatsCorrectly() {
        val sample = """
            {
              "items": [{
                "snippet": {"title": "Aslan Teknoloji"},
                "statistics": {"subscriberCount": "15400", "videoCount": "42", "viewCount": "980000"}
              }]
            }
        """.trimIndent()
        val (ok, msg) = GoogleWorkspaceTools.parseYouTubeChannelJson(sample)
        assertTrue(ok)
        assertTrue(msg.contains("Aslan Teknoloji"))
        assertTrue(msg.contains("15400"))
        assertTrue(msg.contains("42"))
    }

    @Test
    fun parsesGoogleDriveFilesListCorrectly() {
        val sample = """
            {
              "files": [
                {"id": "f1", "name": "Rapor.pdf", "mimeType": "application/pdf"},
                {"id": "f2", "name": "Video.mp4", "mimeType": "video/mp4"}
              ]
            }
        """.trimIndent()
        val files = GoogleWorkspaceTools.parseDriveFilesJson(sample)
        assertEquals(2, files.size)
        assertEquals("Rapor.pdf", files[0].name)
        assertEquals("f2", files[1].id)
    }

    @Test
    fun encodesGmailRawRfc2822Base64Url() {
        val encoded = GoogleWorkspaceTools.buildGmailRawBase64Url(
            to = "test@example.com",
            subject = "Merhaba",
            body = "Aslan test mesaji"
        )
        assertTrue(encoded.isNotBlank())
        assertTrue(!encoded.contains('+'))
        assertTrue(!encoded.contains('/'))
        val decoded = String(java.util.Base64.getUrlDecoder().decode(encoded), Charsets.UTF_8)
        assertTrue(decoded.contains("To: test@example.com"))
        assertTrue(decoded.contains("Subject: Merhaba"))
        assertTrue(decoded.contains("Aslan test mesaji"))
    }

    @Test
    fun parsesKeylessYouTubeAtomRssFeedAndHtmlChannelId() {
        val html = """<html><script>var ytInitialData = {"externalId":"UC_x5XG1OV2P6uZZ5FSM9Ttw"};</script></html>"""
        assertEquals("UC_x5XG1OV2P6uZZ5FSM9Ttw", GoogleWorkspaceTools.extractChannelIdFromHtml(html))

        val xml = """
            <feed xmlns:yt="http://www.youtube.com/xml/schemas/2015" xmlns:media="http://search.yahoo.com/mrss/">
              <title>Aslan &amp; Teknoloji</title>
              <entry>
                <yt:videoId>abc123XYZ</yt:videoId>
                <title>Android 16 &amp; Aslan AI</title>
                <published>2026-12-20T10:00:00+00:00</published>
                <media:description>Tam rehber video.</media:description>
              </entry>
              <entry>
                <yt:videoId>def456UVW</yt:videoId>
                <title>İkinci Video</title>
                <published>2026-12-19T10:00:00+00:00</published>
              </entry>
            </feed>
        """.trimIndent()
        val (channelTitle, videos) = GoogleWorkspaceTools.parseYouTubeAtomFeed(xml, limit = 5)
        assertEquals("Aslan & Teknoloji", channelTitle)
        assertEquals(2, videos.size)
        assertEquals("abc123XYZ", videos[0].videoId)
        assertEquals("Android 16 & Aslan AI", videos[0].title)
    }
}
