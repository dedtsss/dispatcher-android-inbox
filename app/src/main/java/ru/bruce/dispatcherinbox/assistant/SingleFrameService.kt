package ru.bruce.dispatcherinbox.assistant

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.view.WindowManager
import kotlin.math.roundToInt

internal const val PROJECTION_LOG = "CatchingProjection"
internal fun projectionEvent(event: String) { android.util.Log.i(PROJECTION_LOG, event) }

internal enum class FrameEnd(val message: String?) {
    FRAME_READY(null),
    DECLINED("Разрешение не получено. Черновик сохранён, можно прикрепить файл."),
    DIALOG_ERROR("Этот Android не открыл разрешение на снимок. Можно прикрепить файл."),
    CONSENT_TIMEOUT("Время запроса истекло. Нажмите «Снимок экрана» для повтора."),
    START_ERROR("Система не разрешила снимок. Можно прикрепить файл."),
    CONTEXT_LOST("Съёмка остановлена. Черновик не отправлен."),
    OS_STOPPED("Android остановил съёмку. Снимок не добавлен."),
    SCREEN_EMPTY("Android вернул пустой или защищённый экран. Можно прикрепить файл."),
    NO_FRAME("Android не передал снимок. Можно прикрепить файл."),
    READ_ERROR("Не удалось получить снимок. Можно прикрепить файл."),
    SETUP_ERROR("Android не разрешил снять этот экран. Можно прикрепить файл."),
    RELEASE_ERROR("Не удалось штатно завершить съёмку. Снимок не добавлен."),
}

/** Одноразовая заявка в памяти. Все обращения происходят в главном потоке. */
internal object FrameRequest {
    private val gate = OneFrameGate<Bitmap> { it.recycle() }
    val id get() = gate.id
    fun open(token: String, allowed: () -> Boolean, done: (Bitmap?, String?) -> Unit) =
        gate.open(token, allowed, done)
    fun live(token: String) = gate.live(token)
    fun finish(token: String, frame: Bitmap?, reason: FrameEnd) {
        if (id == token) {
            val outcome = if (frame != null && !live(token)) FrameEnd.CONTEXT_LOST else reason
            projectionEvent("terminal=${outcome.name}")
            gate.finish(token, frame, outcome.message)
        } else frame?.recycle()
    }
}

class SingleFrameService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var token: String? = null
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var startup = ProjectionStartup()
    private val stopped = object : MediaProjection.Callback() {
        override fun onStop() = end(null, FrameEnd.OS_STOPPED)
        override fun onCapturedContentResize(width: Int, height: Int) {
            if (token != null) projectionEvent("content_resize=${width}x$height")
        }
        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            if (token != null) projectionEvent("content_visible=$isVisible")
        }
    }
    override fun onBind(intent: Intent?): IBinder? = null
    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra("request")
        if (token != null) return START_NOT_STICKY
        token = id
        startup = ProjectionStartup()
        var stage = "foreground"
        try {
            val channel = "single-screen-frame"
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(channel, "Одноразовый снимок", NotificationManager.IMPORTANCE_LOW))
            val notification = Notification.Builder(this, channel).setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("Catching: один снимок экрана").setOnlyAlertOnce(true).build()
            if (Build.VERSION.SDK_INT >= 29) startForeground(43871, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            else startForeground(43871, notification)
            projectionEvent("foreground_started")
            if (id == null || !FrameRequest.live(id)) { end(null, FrameEnd.CONTEXT_LOST); return START_NOT_STICKY }
            stage = "projection"
            val grant = requireNotNull(requireNotNull(intent).getParcelableExtra<Intent>("grant"))
            val manager = getSystemService(MediaProjectionManager::class.java)
            val mp = requireNotNull(manager.getMediaProjection(Activity.RESULT_OK, grant))
            projection = mp
            mp.registerCallback(stopped, handler)
            projectionEvent("projection_started")
            stage = "virtual_display"
            val metrics = android.util.DisplayMetrics()
            getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(metrics)
            val scale = minOf(1f, 2048f / maxOf(metrics.widthPixels, metrics.heightPixels))
            val w = (metrics.widthPixels * scale).roundToInt().coerceAtLeast(1)
            val h = (metrics.heightPixels * scale).roundToInt().coerceAtLeast(1)
            val imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            reader = imageReader
            val deadline = SystemClock.uptimeMillis() + ProjectionStartup.FRAME_TIMEOUT_MS
            fun timeout() = end(null, if (startup.emptyFrames > 0) FrameEnd.SCREEN_EMPTY else FrameEnd.NO_FRAME)
            imageReader.setOnImageAvailableListener({ source ->
                if (token != id) return@setOnImageAvailableListener
                if (!FrameRequest.live(id)) { end(null, FrameEnd.CONTEXT_LOST); return@setOnImageAvailableListener }
                if (SystemClock.uptimeMillis() >= deadline) { timeout(); return@setOnImageAvailableListener }
                try {
                    // Android может отдать переходный буфер раньше содержимого. Не пишем его и
                    // не ждём дольше прежнего окна. Виртуальный экран и разрешение не создаём повторно.
                    val frame = source.acquireLatestImage()?.use { image ->
                        val plane = image.planes.first()
                        val visible = startup.hasVisibleRgb(plane.buffer, image.width, image.height, plane.rowStride, plane.pixelStride)
                        if (!startup.acceptsFrame(visible)) {
                            if (startup.emptyFrames == 1) projectionEvent("empty_frame_ignored")
                            null
                        } else copy(image)
                    } ?: return@setOnImageAvailableListener
                    if (SystemClock.uptimeMillis() < deadline) end(frame, FrameEnd.FRAME_READY)
                    else { frame.recycle(); timeout() }
                } catch (e: Exception) {
                    projectionEvent("failure=read type=${e.javaClass.simpleName}")
                    end(null, FrameEnd.READ_ERROR)
                }
            }, handler)
            display = requireNotNull(mp.createVirtualDisplay("Catching: один кадр", w, h, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader.surface, null, handler))
            projectionEvent("display_started")
            handler.postAtTime({ timeout() }, deadline)
        } catch (e: Exception) {
            projectionEvent("failure=$stage type=${e.javaClass.simpleName}")
            end(null, FrameEnd.SETUP_ERROR)
        }
        return START_NOT_STICKY
    }
    private fun copy(image: Image): Bitmap {
        val p = image.planes.first()
        require(p.pixelStride == 4 && p.rowStride >= image.width * 4)
        val buf = p.buffer
        val start = buf.position()
        val row = java.nio.ByteBuffer.allocate(image.width * image.height * 4)
        for (y in 0 until image.height) {
            val slice = buf.duplicate()
            slice.position(start + y * p.rowStride)
            slice.limit(start + y * p.rowStride + image.width * 4)
            row.put(slice)
        }
        row.flip()
        return Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(row) }
    }
    private fun end(frame: Bitmap?, outcome: FrameEnd) {
        val id = token
        token = null
        handler.removeCallbacksAndMessages(null)
        var cleanupFailed = false
        fun cleanup(stage: String, work: () -> Unit) {
            try { work() } catch (e: Exception) {
                cleanupFailed = true
                projectionEvent("failure=$stage type=${e.javaClass.simpleName}")
            }
        }
        cleanup("detach_reader") { reader?.setOnImageAvailableListener(null, null) }
        cleanup("release_display") { display?.release() }; display = null
        cleanup("close_reader") { reader?.close() }; reader = null
        cleanup("unregister_projection") { projection?.unregisterCallback(stopped) }
        cleanup("stop_projection") { projection?.stop() }; projection = null
        cleanup("stop_foreground") { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
        if (cleanupFailed || id == null) frame?.recycle()
        if (id != null) {
            if (cleanupFailed) FrameRequest.finish(id, null, FrameEnd.RELEASE_ERROR)
            else FrameRequest.finish(id, frame, outcome)
        }
    }
    override fun onDestroy() { if (token != null) end(null, FrameEnd.OS_STOPPED); super.onDestroy() }
}
