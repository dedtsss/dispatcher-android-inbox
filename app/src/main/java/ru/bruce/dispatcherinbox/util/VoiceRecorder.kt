package ru.bruce.dispatcherinbox.util

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import java.io.File

class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var startedAtElapsedRealtime: Long? = null
    var lastRecordingDurationMs: Long? = null
        private set

    fun start(file: File) {
        check(recorder == null) { "Запись уже идет" }
        val mediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        try {
            mediaRecorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            mediaRecorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mediaRecorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mediaRecorder.setAudioEncodingBitRate(96_000)
            mediaRecorder.setAudioSamplingRate(44_100)
            mediaRecorder.setOutputFile(file.absolutePath)
            mediaRecorder.prepare()
            mediaRecorder.start()
            startedAtElapsedRealtime = android.os.SystemClock.elapsedRealtime()
            recorder = mediaRecorder
            outputFile = file
        } catch (error: Exception) {
            mediaRecorder.release()
            file.delete()
            throw error
        }
    }

    fun stop(): File {
        val activeRecorder = recorder ?: error("Запись не запущена")
        val file = outputFile ?: error("Файл записи не создан")
        lastRecordingDurationMs = startedAtElapsedRealtime?.let { android.os.SystemClock.elapsedRealtime() - it }
        startedAtElapsedRealtime = null
        recorder = null
        outputFile = null
        try {
            activeRecorder.stop()
        } catch (error: RuntimeException) {
            throw IllegalStateException("Не удалось завершить аудиозапись. Исходный файл сохранён в черновике", error)
        } finally {
            activeRecorder.release()
        }
        return file
    }

    fun currentAmplitude(): Int = runCatching {
        recorder?.maxAmplitude ?: 0
    }.getOrDefault(0)

    fun cancel() {
        val file = outputFile
        runCatching { recorder?.stop() }
        recorder?.release()
        recorder = null
        outputFile = null
        startedAtElapsedRealtime = null
        check(file == null || !file.exists() || file.delete()) { "Не удалось удалить временный файл текущей диктовки" }
    }
}
