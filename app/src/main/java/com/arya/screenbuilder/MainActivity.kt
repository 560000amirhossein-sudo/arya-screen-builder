package com.arya.screenbuilder

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.speech.RecognizerIntent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import java.util.Locale

class MainActivity : ComponentActivity() {
    private lateinit var status: TextView
    private lateinit var manager: MediaProjectionManager
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var widthPx = 0
    private var heightPx = 0
    private var density = 0

    private val screenPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            val metrics = resources.displayMetrics
            widthPx = metrics.widthPixels
            heightPx = metrics.heightPixels
            density = metrics.densityDpi
            projection = manager.getMediaProjection(result.resultCode, data)
            capture()
        } else status.text = "اجازهٔ ضبط صفحه داده نشد."
    }

    private val speech = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val phrase = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty().lowercase(Locale("fa"))
        if (phrase.contains("اسکرین") || phrase.contains("صفحه") || phrase.contains("screen")) {
            if (projection == null) askScreenPermission() else capture()
        } else status.text = "فرمان شناخته نشد. بگو: اسکرین بگیر"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 48, 32, 24) }
        layout.addView(TextView(this).apply { text = "آریا اسکرین"; textSize = 28f })
        status = TextView(this).apply { text = "برای شروع، اجازهٔ ضبط صفحه را فعال کن."; textSize = 16f; setPadding(0, 24, 0, 24) }
        layout.addView(status)
        layout.addView(Button(this).apply { text = "فعال‌کردن دسترسی صفحه"; setOnClickListener { askScreenPermission() } })
        layout.addView(Button(this).apply { text = "🎙 فرمان صوتی"; setOnClickListener { listen() } })
        layout.addView(Button(this).apply { text = "گرفتن اسکرین‌شات"; setOnClickListener { if (projection == null) askScreenPermission() else capture() } })
        setContentView(layout)
    }

    private fun askScreenPermission() = screenPermission.launch(manager.createScreenCaptureIntent())

    private fun listen() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fa-IR")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "بگو: اسکرین بگیر")
        }
        try { speech.launch(intent) } catch (_: Exception) { status.text = "تشخیص گفتار روی این گوشی در دسترس نیست." }
    }

    private fun capture() {
        val active = projection ?: return
        try {
            reader?.close()
            val imageReader = ImageReader.newInstance(widthPx, heightPx, PixelFormat.RGBA_8888, 2)
            reader = imageReader
            active.createVirtualDisplay("AryaScreen", widthPx, heightPx, density, 0, imageReader.surface, null, Handler(Looper.getMainLooper()))
            Handler(Looper.getMainLooper()).postDelayed({
                val image = imageReader.acquireLatestImage()
                if (image == null) { status.text = "تصویر آماده نشد؛ دوباره تلاش کن."; return@postDelayed }
                val plane = image.planes[0]
                val paddedWidth = widthPx + (plane.rowStride - plane.pixelStride * widthPx) / plane.pixelStride
                val padded = Bitmap.createBitmap(paddedWidth, heightPx, Bitmap.Config.ARGB_8888)
                padded.copyPixelsFromBuffer(plane.buffer)
                image.close()
                val bitmap = Bitmap.createBitmap(padded, 0, 0, widthPx, heightPx)
                padded.recycle()
                val values = android.content.ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "AryaScreen_${System.currentTimeMillis()}.png")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    if (android.os.Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AryaScreen")
                }
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                val saved = uri?.let { contentResolver.openOutputStream(it)?.use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) } } ?: false
                bitmap.recycle()
                status.text = if (saved) "تصویر در پوشهٔ AryaScreen گالری ذخیره شد." else "ذخیرهٔ تصویر ناموفق بود."
                Toast.makeText(this, status.text, Toast.LENGTH_LONG).show()
            }, 700)
        } catch (e: Exception) { status.text = "خطا: ${e.localizedMessage}" }
    }

    override fun onDestroy() {
        reader?.close()
        projection?.stop()
        super.onDestroy()
    }
}
