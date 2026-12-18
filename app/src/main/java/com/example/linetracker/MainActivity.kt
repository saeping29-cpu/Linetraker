package com.example.linetracker

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(this, CaptureAndTrackService::class.java).apply {
                putExtra("RESULT_CODE", result.resultCode)
                putExtra("DATA", result.data)
            }
            startForegroundService(serviceIntent)
            Toast.makeText(this, "공 판독 미리보기를 시작합니다.", Toast.LENGTH_SHORT).show()
            moveTaskToBack(true)
        } else {
            Toast.makeText(this, "화면 캡처 권한이 거부되었습니다.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }

        statusText = TextView(this).apply {
            textSize = 16f
            setPadding(0, 0, 0, 32)
        }

        val btnOverlay = Button(this).apply {
            text = "미리보기 창 표시 권한 설정"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        }

        val btnAccessibility = Button(this).apply {
            text = "접근성 설정 (자동 터치 선택 시에만 필요)"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        val btnStart = Button(this).apply {
            text = "화면 캡처 시작 (수동 조작 가능)"
            setOnClickListener {
                val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                screenCaptureLauncher.launch(mpManager.createScreenCaptureIntent())
            }
        }

        layout.addView(statusText)
        val btnStop = Button(this).apply {
            text = "추적 서비스 종료"
            setOnClickListener {
                stopService(Intent(this@MainActivity, CaptureAndTrackService::class.java))
                Toast.makeText(this@MainActivity, "추적 서비스를 종료했습니다.", Toast.LENGTH_SHORT).show()
            }
        }
        layout.addView(btnOverlay)
        layout.addView(btnStop)
        layout.addView(btnAccessibility)
        layout.addView(btnStart)
        setContentView(layout)
    }

    override fun onResume() {
        super.onResume()
        val accOk = if (AutoSwingAccessibilityService.instance != null) "활성화됨" else "비활성화"
        val previewOk = if (Settings.canDrawOverlays(this)) "허용됨" else "권한 필요"
        statusText.text = "미리보기: $previewOk | 접근성: $accOk"
    }
}
