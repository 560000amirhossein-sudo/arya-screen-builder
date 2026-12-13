package com.arya.screenbuilder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.ImageReader
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.content.ContentValues
import android.widget.Toast
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

class ScreenCommandService : Service() {
    companion object {
        const val ACTION_START = "com.arya.screenbuilder.START"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "result_data"
        const val EXTRA_WIDTH = "width"
        const val EXTRA_HEIGHT = "height"
        const val EXTRA_DENSITY = "density"
        private const val CHANNEL_ID = "arya_screen_listener"
        private const val NOTIFICATION_ID = 73
    }

    private val running = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var screenWidth = 0
    private var screenHeight = 0
    private var screenDensity = 0
    private var audioRecord: AudioRecord? = null
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var lastCaptureAt = 0L
    private var listenThread: Thread? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != ACTION_START) {
            stopSelf()
            return START_NOT_STICKY
        }
        createNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        try {
            screenWidth = intent.getIntExtra(EXTRA_WIDTH, 0)
            screenHeight = intent.getIntExtra(EXTRA_HEIGHT, 0)
            screenDensity = intent.getIntExtra(EXTRA_DENSITY, 0)
            val data = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
                       else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_DATA)
            if (data == null || screenWidth <= 0 || screenHeight <= 0) {
                stopSelf()
                return START_NOT_STICKY
            }
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(intent.getIntExtra(EXTRA_RESULT_CODE, 0), data)
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { stopSelf() }
            }, mainHandler)
            imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2)
            virtualDisplay = projection?.createVirtualDisplay(
                "AryaScreenCapture", screenWidth, screenHeight, screenDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader!!.surface, null, mainHandler
            )
            startOfflineListening()
        } catch (e: Exception) {
            toast("راه‌اندازی ناموفق: ${e.localizedMessage ?: "خطای نامشخص"}")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startOfflineListening() {
        if (!running.compareAndSet(false, true)) return
        listenThread = Thread {
            try {
                val modelDir = File(filesDir, "fa_model")
                if (!File(modelDir, "am").exists()) copyAssetFolder("model", modelDir)
                model = Model(modelDir.absolutePath)
                recognizer = Recognizer(model, 16000.0f)
                val minBytes = AudioRecord.getMinBufferSize(
                    16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                val bufferSize = maxOf(minBytes, 8192)
                val recorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC, 16000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
                audioRecord = recorder
                if (recorder.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("میکروفون آماده نیست")
                val samples = ShortArray(4096)
                val bytes = ByteArray(samples.size * 2)
                recorder.startRecording()
                while (running.get() && !Thread.currentThread().isInterrupted) {
                    val count = recorder.read(samples, 0, samples.size)
                    if (count > 0) {
                        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                        for (i in 0 until count) bb.putShort(samples[i])
                        val activeRecognizer = recognizer ?: continue
                        val completed = activeRecognizer.acceptWaveForm(bytes, count * 2)
                        val json = if (completed) activeRecognizer.result else activeRecognizer.partialResult
                        val spoken = JSONObject(json).optString(if (completed) "text" else "partial").trim()
                        val normalized = spoken.replace("‌", " ").replace("ي", "ی").replace("ك", "ک")
                        if (normalized.contains("اسکرین") || normalized.contains("اسکرین شات") ||
                            normalized.contains("صفحه بگیر") || normalized.contains("عکس بگیر")) {
                            val now = System.currentTimeMillis()
                            if (now - lastCaptureAt > 2500) {
                                lastCaptureAt = now
                                mainHandler.post { captureScreenshot() }
                            }
                        }
                    }
                }
                recorder.stop()
                recorder.release()
            } catch (e: Exception) {
                toast("شنود آفلاین متوقف شد: ${e.localizedMessage ?: "خطا"}")
                stopSelf()
            }
        }.apply { name = "AryaOfflinePersianListener"; start() }
    }

    private fun copyAssetFolder(assetPath: String, destination: File) {
        val children = assets.list(assetPath) ?: emptyArray()
        if (children.isEmpty()) {
            destination.parentFile?.mkdirs()
            assets.open(assetPath).use { input -> destination.outputStream().use { output -> input.copyTo(output) } }
        } else {
            destination.mkdirs()
            for (child in children) copyAssetFolder("$assetPath/$child", File(destination, child))
        }
    }

    private fun captureScreenshot() {
        try {
            val reader = imageReader ?: return
            mainHandler.postDelayed({
                try {
                    val image = reader.acquireLatestImage()
                    if (image == null) {
                        toast("تصویر آماده نشد؛ دوباره فرمان بده.")
                        return@postDelayed
                    }
                    val plane = image.planes[0]
                    val paddedWidth = screenWidth + (plane.rowStride - plane.pixelStride * screenWidth) / plane.pixelStride
                    val padded = Bitmap.createBitmap(paddedWidth, screenHeight, Bitmap.Config.ARGB_8888)
                    padded.copyPixelsFromBuffer(plane.buffer)
                    image.close()
                    val bitmap = Bitmap.createBitmap(padded, 0, 0, screenWidth, screenHeight)
                    padded.recycle()
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, "AryaScreen_${System.currentTimeMillis()}.png")
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                        if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AryaScreen")
                    }
                    val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    val saved = uri?.let { contentResolver.openOutputStream(it)?.use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) } } ?: false
                    bitmap.recycle()
                    toast(if (saved) "اسکرین‌شات ذخیره شد." else "ذخیره اسکرین‌شات ناموفق بود.")
                } catch (e: Exception) {
                    toast("خطای ثبت تصویر: ${e.localizedMessage ?: "خطا"}")
                }
            }, 450)
        } catch (e: Exception) {
            toast("خطای ثبت تصویر: ${e.localizedMessage ?: "خطا"}")
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "شنود آریا اسکرین", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, ScreenCommandService::class.java).apply { action = "STOP" }
        val pending = PendingIntent.getService(this, 74, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)
        return builder.setContentTitle("آریا اسکرین فعال است")
            .setContentText("شنود آفلاین فارسی روشن است. برای توقف لمس کن.")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .addAction(Notification.Action.Builder(null, "توقف", pending).build())
            .setOngoing(true).build()
    }

    private fun toast(message: String) {
        mainHandler.post { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
    }

    override fun onDestroy() {
        running.set(false)
        listenThread?.interrupt()
        try { audioRecord?.stop() } catch (_: Exception) {}
        audioRecord?.release()
        recognizer?.close()
        model?.close()
        virtualDisplay?.release()
        imageReader?.close()
        projection?.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
