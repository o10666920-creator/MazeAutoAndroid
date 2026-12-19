package com.example.mazeauto

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.view.Gravity

class MainActivity : Activity() {
    private val requestCapture = 1001
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val title = TextView(this).apply {
            text = "미로 자동 클리어\n\n1) 접근성 권한을 켭니다.\n2) 화면 캡처를 허용합니다.\n3) 게임 화면에서 분석을 시작합니다."
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(28, 32, 28, 32)
        }
        val accessibility = Button(this).apply {
            text = "접근성 설정 열기"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        val overlayPermission = Button(this).apply {
            text = "화면 위 진행창 권한 설정"
            setOnClickListener {
                if (android.os.Build.VERSION.SDK_INT >= 23 &&
                    !Settings.canDrawOverlays(this@MainActivity)) {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                }
            }
        }
        val capture = Button(this).apply {
            text = "화면 캡처 권한 요청"
            setOnClickListener {
                val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                startActivityForResult(mgr.createScreenCaptureIntent(), requestCapture)
            }
        }
        val autoplay = Button(this).apply {
            text = "자동 클릭 시작"
            setOnClickListener {
                startService(Intent(this@MainActivity, MazeCaptureService::class.java).apply {
                    action = MazeCaptureService.ACTION_AUTOPLAY_ON
                })
                text = "자동 클릭 시작 요청됨"
            }
        }
        val stopAutoplay = Button(this).apply {
            text = "자동 클릭 중지"
            setOnClickListener {
                startService(Intent(this@MainActivity, MazeCaptureService::class.java).apply {
                    action = MazeCaptureService.ACTION_AUTOPLAY_OFF
                })
                autoplay.text = "자동 클릭 시작"
            }
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(24, 24, 24, 24)
            addView(title)
            addView(accessibility)
            addView(overlayPermission)
            addView(capture)
            addView(autoplay)
            addView(stopAutoplay)
        }
        setContentView(layout)
    }

    @Deprecated("Deprecated in Android API; kept for broad device compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == requestCapture && resultCode == RESULT_OK && data != null) {
            val service = Intent(this, MazeCaptureService::class.java).apply {
                putExtra("resultCode", resultCode)
                putExtra("captureData", data)
            }
            startForegroundService(service)
        }
    }
}
