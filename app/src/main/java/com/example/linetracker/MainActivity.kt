package com.example.linetracker

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.ClipData
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.content.ClipboardManager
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
            Toast.makeText(this, "야구공 추적 창을 시작했습니다.", Toast.LENGTH_SHORT).show()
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
            text = "1. 다른 앱 위에 표시 권한 허용"
            setOnClickListener {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            }
        }

        val btnAccessibility = Button(this).apply {
            text = "2. 접근성 서비스(자동 스윙) 활성화"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        val btnStart = Button(this).apply {
            text = "3. 화면 캡처 및 추적 시작"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, "먼저 오버레이 권한을 허용하세요.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                screenCaptureLauncher.launch(mpManager.createScreenCaptureIntent())
            }
        }

        layout.addView(statusText)
        layout.addView(btnOverlay)
        layout.addView(btnAccessibility)
        layout.addView(btnStart)
        setContentView(layout)

        val diagnostics = getSharedPreferences(LineTrackerApplication.PREFS, MODE_PRIVATE)
        val lastCrash = diagnostics.getString(LineTrackerApplication.KEY_LAST_CRASH, null)
        if (!lastCrash.isNullOrBlank()) {
            diagnostics.edit().remove(LineTrackerApplication.KEY_LAST_CRASH).apply()
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("이전 실행 종료 원인")
                .setMessage(lastCrash.take(6000))
                .setPositiveButton("오류 복사") { _, _ ->
                    val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("LineTracker crash", lastCrash))
                    Toast.makeText(this, "오류 내용이 복사됐습니다. 채팅에 붙여넣어 주세요.", Toast.LENGTH_LONG).show()
                }
                .setNegativeButton("닫기", null)
                .show()
        }
    }

    override fun onResume() {
        super.onResume()
        val overlayOk = if (Settings.canDrawOverlays(this)) "허용됨" else "미허용"
        val accOk = if (AutoSwingAccessibilityService.instance != null) "활성화됨" else "비활성화"
        statusText.text = "오버레이 권한: $overlayOk | 자동 스윙(접근성): $accOk"
    }
}
