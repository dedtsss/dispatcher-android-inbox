package ru.bruce.dispatcherinbox.transcription

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import com.google.gson.Gson
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

enum class TranscriptionProvider { OPENROUTER, OPENAI }

class AudioTranscriber(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(5, TimeUnit.MINUTES).build(),
    private val openRouterUrl: String = "https://openrouter.ai/api/v1/audio/transcriptions",
    private val openAiUrl: String = "https://api.openai.com/v1/audio/transcriptions",
) {
    suspend fun transcribe(file: File, provider: TranscriptionProvider, apiKey: String): String = withContext(Dispatchers.IO) {
        require(file.isFile && file.length() > 0) { "Аудио для распознавания не найдено" }
        require(apiKey.isNotBlank()) { "Введите API-ключ выбранного провайдера в настройках" }
        val model = if (provider == TranscriptionProvider.OPENROUTER) "openai/whisper-1" else "gpt-4o-transcribe"
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", file.name.ifBlank { "recording.m4a" }, file.asRequestBody("audio/mp4".toMediaType()))
            .addFormDataPart("model", model)
            .addFormDataPart("language", "ru")
            .addFormDataPart("response_format", "json")
            .build()
        val request = Request.Builder().url(if (provider == TranscriptionProvider.OPENROUTER) openRouterUrl else openAiUrl)
            .header("Authorization", "Bearer $apiKey").post(body).build()
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWith(Result.failure(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            val payload = it.body?.string().orEmpty()
                            if (!it.isSuccessful) throw IOException("Распознавание отклонено (HTTP ${it.code})")
                            val text = Gson().fromJson(payload, TranscriptionResponse::class.java)?.text.orEmpty()
                            if (text.isEmpty()) throw IOException("Сервис вернул пустой текст распознавания")
                            text
                        }
                    }
                    continuation.resumeWith(result)
                }
            })
        }
    }

    private data class TranscriptionResponse(val text: String? = null)
}
