package dev.dubr1k.gigaam.ai

import java.io.ByteArrayOutputStream
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiNetworkTest {
    private class Response(url: URL, val status: Int, val json: String) : HttpsURLConnection(url) {
        val sent = ByteArrayOutputStream()
        var closed = false
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun disconnect() { closed = true }
        override fun getCipherSuite() = "test"
        override fun getServerCertificates() = emptyArray<Certificate>()
        override fun getLocalCertificates() = emptyArray<Certificate>()
        override fun getOutputStream() = sent
        override fun getInputStream() = json.byteInputStream()
        override fun getResponseCode() = status
    }

    @Test fun onlyTextAndNoRedirect() = runBlocking {
        lateinit var response: Response
        val api = AiNetwork(OPEN_AI, "test", 600) { url ->
            Response(url, 200, """{"choices":[{"finish_reason":"stop","message":{"content":"Done"}}]}""")
                .also { response = it }
        }
        assertEquals("Done", api.complete("chat", "Task", "Source", 320))
        assertEquals("$OPEN_AI/chat/completions", response.url.toString())
        assertEquals(600_000, response.readTimeout)
        assertTrue(response.closed)
        assertFalse(response.instanceFollowRedirects)
        val body = JSONObject(response.sent.toString("UTF-8"))
        assertEquals(setOf("model", "messages", "max_completion_tokens"), body.keys().asSequence().toSet())
        assertEquals(320, body.getInt("max_completion_tokens"))
        val messages = body.getJSONArray("messages")
        assertEquals(2, messages.length())
        assertEquals("Task", messages.getJSONObject(0).getString("content"))
        assertEquals("Source", messages.getJSONObject(1).getString("content"))
        val redirect = AiNetwork(ROUTER, "test") { Response(it, 302, "private") }
        val error = runCatching { redirect.catalog() }.exceptionOrNull()
        assertEquals(302, (error as HttpFailure).status)
        assertNull(error.message)
    }

    @Test fun publicCatalogDoesNotProveRouterKeyValidity() = runBlocking {
        val paths = mutableListOf<String>()
        val api = AiNetwork(ROUTER, "test") { url ->
            paths += url.path
            Response(url, 401, "{}")
        }
        assertTrue(runCatching { api.catalog() }.exceptionOrNull() is HttpFailure)
        assertEquals(listOf("/api/v1/key"), paths)
    }

    @Test fun rejectPartial() = runBlocking {
        val api = AiNetwork(ROUTER, "test") {
            Response(it, 200, """{"choices":[{"finish_reason":"length","message":{"content":"Part"}}]}""")
        }
        assertTrue(runCatching { api.complete("chat", "task", "text", 128) }.exceptionOrNull() is IncompleteResponse)
    }
}