package com.example.linetracker

import android.app.AlertDialog
import android.content.Context
import android.graphics.RectF
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

/** Adjust normalized screen coordinates. Changes take effect only on confirmation. */
object RegionCalibrationDialog {
    fun show(context: Context, initial: RectF, onApply: (RectF) -> Unit) {
        val density = context.resources.displayMetrics.density
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20*density).toInt(), (8*density).toInt(), (20*density).toInt(), 0)
        }
        val values = intArrayOf(
            (initial.left * 100).toInt(), (initial.top * 100).toInt(),
            (initial.right * 100).toInt(), (initial.bottom * 100).toInt()
        )
        val names = arrayOf("왼쪽", "위쪽", "오른쪽", "아래쪽")
        val labels = ArrayList<TextView>()
        for (i in 0..3) {
            val label = TextView(context).apply { text = "${names[i]} ${values[i]}%" }
            labels.add(label)
            layout.addView(label)
            layout.addView(SeekBar(context).apply {
                max = 100
                progress = values[i]
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                        values[i] = progress
                        label.text = "${names[i]} $progress%"
                    }
                    override fun onStartTrackingTouch(bar: SeekBar?) {}
                    override fun onStopTrackingTouch(bar: SeekBar?) {}
                })
            })
        }
        val dialog = AlertDialog.Builder(context)
            .setTitle("탐지 범위 조정")
            .setView(android.widget.ScrollView(context).apply { addView(layout) })
            .setNegativeButton("취소", null)
            .setNeutralButton("기본값", null)
            .setPositiveButton("적용", null)
            .create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.setOnShowListener {
            dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (values[2] - values[0] < 5 || values[3] - values[1] < 5) {
                    android.widget.Toast.makeText(context, "가로와 세로를 각각 5% 이상으로 설정하세요.", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    onApply(RectF(values[0]/100f, values[1]/100f, values[2]/100f, values[3]/100f))
                    dialog.dismiss()
                }
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                onApply(RectF(0.36f, 0.19f, 0.64f, 0.92f))
                dialog.dismiss()
            }
        }
        dialog.show()
    }
}
