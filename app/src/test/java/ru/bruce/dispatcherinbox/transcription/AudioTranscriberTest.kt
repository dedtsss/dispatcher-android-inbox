package ru.bruce.dispatcherinbox.transcription

import kotlinx.coroutines.runBlocking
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
            assertTrue(body.contains("name=\"model\"\r\n\r\nopenai/whisper-1"))
            assertTrue(body.contains("name=\"language\"\r\n\r\nru"))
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
}
