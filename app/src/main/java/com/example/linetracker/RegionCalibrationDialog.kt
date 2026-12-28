package com.example.linetracker

import android.app.AlertDialog
import android.content.Context
import android.view.WindowManager

/** The fixed region is shared with the detector and HUD. */
object RegionCalibrationDialog {
    fun show(context: Context) {
        val dialog = AlertDialog.Builder(context)
            .setTitle("탐지 범위 확인")
            .setMessage("왼쪽 ${DetectionRegion.LEFT}%\n위쪽 ${DetectionRegion.TOP}%\n오른쪽 ${DetectionRegion.RIGHT}%\n아래쪽 ${DetectionRegion.BOTTOM}%")
            .setPositiveButton("확인", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.show()
    }
}
