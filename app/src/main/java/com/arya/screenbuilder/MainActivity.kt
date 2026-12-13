package com.arya.screenbuilder

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    private lateinit var status: TextView
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) askProjection() else status.text = "برای شنود آفلاین باید اجازه میکروفون را بدهی."
    }
    private val projectionPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            val metrics = resources.displayMetrics
            val service = Intent(this, ScreenCommandService::class.java).apply {
                action = ScreenCommandService.ACTION_START
                putExtra(ScreenCommandService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCommandService.EXTRA_DATA, data)
                putExtra(ScreenCommandService.EXTRA_WIDTH, metrics.widthPixels)
                putExtra(ScreenCommandService.EXTRA_HEIGHT, metrics.heightPixels)
                putExtra(ScreenCommandService.EXTRA_DENSITY, metrics.densityDpi)
            }
            ContextCompat.startForegroundService(this, service)
            status.text = "شنود آفلاین فارسی فعال شد. بگو: اسکرین بگیر"
        } else status.text = "اجازه ضبط صفحه داده نشد."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 48, 36, 24)
        }
        layout.addView(TextView(this).apply {
            text = "آریا اسکرین"
            textSize = 28f
        })
        status = TextView(this).apply {
            text = "برای شروع شنود آفلاین، دکمه زیر را بزن."
            textSize = 16f
            setPadding(0, 24, 0, 24)
        }
        layout.addView(status)
        layout.addView(Button(this).apply {
            text = "🎙 شروع شنود آفلاین"
            setOnClickListener {
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    askProjection()
                } else micPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
        })
        layout.addView(Button(this).apply {
            text = "توقف شنود"
            setOnClickListener {
                stopService(Intent(this@MainActivity, ScreenCommandService::class.java))
                status.text = "شنود متوقف شد."
            }
        })
        setContentView(layout)
    }

    private fun askProjection() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionPermission.launch(manager.createScreenCaptureIntent())
    }
}
