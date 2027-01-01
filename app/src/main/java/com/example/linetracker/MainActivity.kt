package com.example.linetracker

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.ScrollView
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
            Toast.makeText(this, "야구공 추적 창을 시작했습니다.", Toast.LENGTH_SHORT).show()
            moveTaskToBack(true)
        } else {
            Toast.makeText(this, "화면 캡처 권한이 거부되었습니다.", Toast.LENGTH_SHORT).show()
        }
    }

    private val saveErrorReport = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            try {
                val report = CrashDiagnostics.reportFile(this)
                val output = contentResolver.openOutputStream(uri) ?: error("Cannot open selected file")
                output.use { out -> report.inputStream().use { it.copyTo(out) } }
                Toast.makeText(this, "오류 기록 저장 완료", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                CrashDiagnostics.recoverable("export_error_report", e)
                Toast.makeText(this, "오류 기록 저장 실패", Toast.LENGTH_SHORT).show()
            }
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
        layout.addView(CheckBox(this).apply {
            val modes = getSharedPreferences("timing_engine", Context.MODE_PRIVATE)
            text = "v19 실험 타격 모드 (끄면 v18)"
            isChecked = modes.getBoolean("adaptive_v19", true)
            setOnCheckedChangeListener { _, checked ->
                modes.edit().putBoolean("adaptive_v19", checked).apply()
                Toast.makeText(this@MainActivity, "다음 추적 시작 시 적용", Toast.LENGTH_SHORT).show()
            }
        })
        layout.addView(btnStart)
        layout.addView(Button(this).apply {
            text = "터치 입력 지연 테스트 (10회)"
            setOnClickListener { startActivity(Intent(this@MainActivity, InputLatencyActivity::class.java)) }
        })
        layout.addView(Button(this).apply {
            text = "최근 오류 기록 저장"
            setOnClickListener {
                if (CrashDiagnostics.reportFile(this@MainActivity).length() > 0) {
                    saveErrorReport.launch("LineTracker-errors.txt")
                } else {
                    Toast.makeText(this@MainActivity, "아직 기록된 오류가 없습니다.", Toast.LENGTH_SHORT).show()
                }
            }
        })
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(layout) })
    }

    override fun onResume() {
        super.onResume()
        val overlayOk = if (Settings.canDrawOverlays(this)) "허용됨" else "미허용"
        val accOk = if (AutoSwingAccessibilityService.instance != null) "활성화됨" else "비활성화"
        statusText.text = "오버레이 권한: $overlayOk | 자동 스윙(접근성): $accOk"
    }
}
