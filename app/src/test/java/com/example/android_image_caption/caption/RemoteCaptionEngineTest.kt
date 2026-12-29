package com.example.android_image_caption.caption

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RemoteCaptionEngineTest {
    @Test fun multipartAndResponseContract() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"api_version":"1","captions":{"vi":"một chiếc xe"},"seconds":0.3}"""))
            val engine = RemoteCaptionEngine(server.url("/caption").toString(), allowHttp = true)
            val result = engine.caption(byteArrayOf(1, 2), CaptionLanguage.VIETNAMESE)
            assertEquals("một chiếc xe", result.text)
            val request = server.takeRequest()
            assertEquals("/caption", request.path)
            val raw = request.body.readUtf8()
            assertTrue(raw.contains("name=\"image\""))
            assertTrue(raw.contains("name=\"language\""))
            assertTrue(raw.contains("vi"))
        }
    }

    @Test fun acceptReverseProxySubpathAndRejectLegacyOrTraversal() {
        assertTrue(RemoteCaptionEngine("https://example.test/bicap/caption").available)
        assertTrue(RemoteCaptionEngine("http://192.168.1.33:8000/bicap/caption", allowHttp = true).available)
        assertFalse(RemoteCaptionEngine("https://example.test/predict").available)
        assertFalse(RemoteCaptionEngine("https://example.test//caption").available)
        assertFalse(RemoteCaptionEngine("https://example.test/bicap/../caption").available)
        assertFalse(RemoteCaptionEngine("http://example.test/caption").available)
    }

    @Test fun rejectLegacyResponse() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"caption":"old"}"""))
            val engine = RemoteCaptionEngine(server.url("/caption").toString(), allowHttp = true)
            try {
                engine.caption(byteArrayOf(1), CaptionLanguage.ENGLISH)
                fail("Legacy response must not be accepted")
            } catch (e: CaptionException) {
                assertEquals(CaptionError.INVALID_RESPONSE, e.error)
            }
        }
    }
}
