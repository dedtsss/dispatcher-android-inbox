package ru.bruce.dispatcherinbox.transcription

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import okhttp3.EventListener
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.SocketPolicy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AudioTranscriberTest {
    @Test fun openRouterUsesOfficialMultipartEndpointAndPreservesVerbatimRussianText() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("{\"text\":\"  Привет, мир!\\n\"}"))
        server.start()
        val audio = File.createTempFile("synthetic-", ".m4a").apply { writeBytes(byteArrayOf(0, 1, 2, 3)) }
        try {
            val result = AudioTranscriber(openRouterUrl = server.url("/api/v1/audio/transcriptions").toString())
                .transcribe(audio, TranscriptionProvider.OPENROUTER, "unit-test-key")
            val request = server.takeRequest()
            assertEquals("/api/v1/audio/transcriptions", request.path)
            assertEquals("Bearer unit-test-key", request.getHeader("Authorization"))
            val body = request.body.readUtf8()
            assertEquals("openai/whisper-1", multipartField(body, "model"))
            assertEquals("ru", multipartField(body, "language"))
            assertTrue(body.contains("name=\"file\"; filename=\"${audio.name}\""))
            assertEquals("  Привет, мир!\n", result)
        } finally {
            audio.delete()
            server.shutdown()
        }
    }

    @Test fun openAiUsesMultipartTranscriptionsEndpoint() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("{\"text\":\"Точная фраза.\"}"))
        server.start()
        val audio = File.createTempFile("synthetic-", ".m4a").apply { writeBytes(byteArrayOf(3, 2, 1)) }
        try {
            val result = AudioTranscriber(openAiUrl = server.url("/v1/audio/transcriptions").toString())
                .transcribe(audio, TranscriptionProvider.OPENAI, "fake-key")
            val request = server.takeRequest()
            assertEquals("/v1/audio/transcriptions", request.path)
            assertEquals("Bearer fake-key", request.getHeader("Authorization"))
            assertTrue(request.body.readUtf8().contains("gpt-4o-transcribe"))
            assertEquals("Точная фраза.", result)
        } finally {
            audio.delete()
            server.shutdown()
        }
    }

    @Test fun cancellingHungTranscriptionCancelsActualNetworkCall() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.start()
        val cancelled = CountDownLatch(1)
        val client = OkHttpClient.Builder().eventListener(object : EventListener() {
            override fun canceled(call: Call) { cancelled.countDown() }
        }).build()
        val audio = File.createTempFile("synthetic-cancel-", ".m4a").apply { writeBytes(byteArrayOf(1, 2)) }
        try {
            val request = async {
                AudioTranscriber(client = client, openAiUrl = server.url("/").toString())
                    .transcribe(audio, TranscriptionProvider.OPENAI, "fake-key")
            }
            try {
                assertTrue(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) != null })
            } finally { request.cancelAndJoin() }
            assertTrue(withContext(Dispatchers.IO) { cancelled.await(3, TimeUnit.SECONDS) })
        } finally {
            audio.delete()
            server.shutdown()
        }
    }

    private fun multipartField(body: String, name: String): String {
        val fieldStart = body.indexOf("name=\"$name\"")
        require(fieldStart >= 0) { "Missing multipart field: $name" }
        val valueStart = body.indexOf("\r\n\r\n", fieldStart)
        require(valueStart >= 0) { "Missing multipart field value: $name" }
        val valueEnd = body.indexOf("\r\n", valueStart + 4)
        require(valueEnd >= 0) { "Unterminated multipart field value: $name" }
        return body.substring(valueStart + 4, valueEnd)
    }
}
