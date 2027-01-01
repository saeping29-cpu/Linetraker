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
import android.widget.RadioButton
import android.widget.RadioGroup
import android.view.View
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
        layout.addView(RadioGroup(this).apply {
            val modes = getSharedPreferences("timing_engine", Context.MODE_PRIVATE)
            val selected = modes.getInt("timing_mode", if (modes.getBoolean("adaptive_v19", true)) 20 else 18)
            val options = listOf(24 to "v24 다영상 신경망 (실험)", 22 to "v22 다중 후보 (실험)", 23 to "v22 다중 후보 + TTC (실험)", 21 to "v21 좌우 오차 보정 (실험)", 20 to "v20 학습 타격", 19 to "v19 기존 타격", 18 to "v18 기존 타격")
            val ids = mutableMapOf<Int, Int>()
            for ((mode, label) in options) {
                val button = RadioButton(this@MainActivity).apply {
                    id = View.generateViewId()
                    text = label
                }
                ids[button.id] = mode
                addView(button)
                if (mode == selected) check(button.id)
            }
            setOnCheckedChangeListener { _, checkedId ->
                val mode = ids[checkedId] ?: return@setOnCheckedChangeListener
                modes.edit().putInt("timing_mode", mode).putBoolean("adaptive_v19", mode >= 19).apply()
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
