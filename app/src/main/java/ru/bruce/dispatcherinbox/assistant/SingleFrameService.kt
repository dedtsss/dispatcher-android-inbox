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

/** Одноразовая заявка живёт только в памяти и только пока открыта вызвавшая её панель. */
internal val FrameRequest = OneFrameGate<Bitmap> { it.recycle() }

class SingleFrameService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var token: String? = null
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private val stopped = object : MediaProjection.Callback() {
        override fun onStop() = end(null, "Android остановил съёмку. Снимок не добавлен.")
    }
    override fun onBind(intent: Intent?): IBinder? = null
    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra("request")
        if (token != null) return START_NOT_STICKY
        token = id
        try {
            val channel = "single-screen-frame"
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(channel, "Одноразовый снимок", NotificationManager.IMPORTANCE_LOW))
            val notification = Notification.Builder(this, channel).setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("Catching: один снимок экрана").setOnlyAlertOnce(true).build()
            if (Build.VERSION.SDK_INT >= 29) startForeground(43871, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            else startForeground(43871, notification)
            if (id == null || !FrameRequest.live(id)) { end(null, "Запрос отменён"); return START_NOT_STICKY }
            val grant = requireNotNull(requireNotNull(intent).getParcelableExtra<Intent>("grant"))
            val manager = getSystemService(MediaProjectionManager::class.java)
            val mp = requireNotNull(manager.getMediaProjection(Activity.RESULT_OK, grant))
            projection = mp
            mp.registerCallback(stopped, handler)
            val metrics = android.util.DisplayMetrics()
            getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(metrics)
            val scale = minOf(1f, 2048f / maxOf(metrics.widthPixels, metrics.heightPixels))
            val w = (metrics.widthPixels * scale).roundToInt().coerceAtLeast(1)
            val h = (metrics.heightPixels * scale).roundToInt().coerceAtLeast(1)
            val imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 1)
            reader = imageReader
            imageReader.setOnImageAvailableListener({ source ->
                if (token != id) return@setOnImageAvailableListener
                if (!FrameRequest.live(id)) { end(null, "Запрос отменён"); return@setOnImageAvailableListener }
                try {
                    val frame = source.acquireNextImage()?.use { copy(it) } ?: return@setOnImageAvailableListener
                    if (allBlack(frame)) { frame.recycle(); end(null, "Android вернул пустой или защищённый экран. Можно прикрепить файл.") }
                    else end(frame, null)
                } catch (_: Exception) { end(null, "Не удалось получить снимок. Можно прикрепить файл.") }
            }, handler)
            display = mp.createVirtualDisplay("Catching: один кадр", w, h, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader.surface, null, handler)
            handler.postDelayed({ end(null, "Android не передал снимок. Можно прикрепить файл.") }, 3000)
        } catch (_: Exception) { end(null, "Android не разрешил снять этот экран. Можно прикрепить файл.") }
        return START_NOT_STICKY
    }
    private fun copy(image: Image): Bitmap {
        val p = image.planes.first()
        require(p.pixelStride == 4 && p.rowStride >= image.width * 4)
        val buf = p.buffer
        val row = java.nio.ByteBuffer.allocate(image.width * image.height * 4)
        for (y in 0 until image.height) {
            val slice = buf.duplicate()
            slice.position(y * p.rowStride)
            slice.limit(y * p.rowStride + image.width * 4)
            row.put(slice)
        }
        row.flip()
        return Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(row) }
    }
    private fun allBlack(bitmap: Bitmap): Boolean {
        for (y in 1..16) for (x in 1..16) {
            if ((bitmap.getPixel(bitmap.width*x/17, bitmap.height*y/17) and 0xffffff) != 0) return false
        }
        return true
    }
    private fun end(frame: Bitmap?, message: String?) {
        val id = token
        token = null
        handler.removeCallbacksAndMessages(null)
        reader?.setOnImageAvailableListener(null, null)
        display?.release(); display = null
        reader?.close(); reader = null
        projection?.unregisterCallback(stopped); projection?.stop(); projection = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        if (id != null) FrameRequest.finish(id, frame, message) else frame?.recycle()
    }
    override fun onDestroy() { if (token != null) end(null, "Съёмка остановлена"); super.onDestroy() }
}
