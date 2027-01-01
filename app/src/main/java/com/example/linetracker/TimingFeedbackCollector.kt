package com.example.linetracker

import android.content.Context
import android.graphics.Rect as AndroidRect
import android.util.Base64
import android.util.Log
import android.os.SystemClock
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/** Vision-thread only. User supplies three actual result appearances; no OCR guesses. */
class TimingFeedbackCollector(context:Context) {
    private val prefs=context.getSharedPreferences("timing_result_templates",Context.MODE_PRIVATE)
    private val gate=SwingTimingModel.FeedbackGate()
    private val small=Mat()
    private val rgba=ByteArray(24*12*4)
    private val rgb=ByteArray(24*12*3)
    private var region=loadRegion()
    private var templates=load()
    private var capture=0
    private var expires=0L
    private fun loadRegion():AndroidRect? {
        val a=prefs.getString("region",null)?.split(",")?.mapNotNull{it.toIntOrNull()} ?: return null
        if(a.size!=4 || a.any{it !in 0..10000} || a[2]<=a[0] || a[3]<=a[1])return null
        return AndroidRect(a[0],a[1],a[2],a[3])
    }
    private fun load():SwingTimingModel.FeedbackTemplates {
        fun read(i:Int)=try{prefs.getString("label_$i",null)?.let{Base64.decode(it,Base64.NO_WRAP)}}catch(_:Exception){null}
        return SwingTimingModel.FeedbackTemplates(read(1),read(2),read(3))
    }
    fun setRegion(l:Float,t:Float,r:Float,b:Float) {
        val a=listOf(l,t,r,b).map{(it*10000).toInt().coerceIn(0,10000)}
        if(a[2]-a[0]<100||a[3]-a[1]<100)return
        prefs.edit().putString("region",a.joinToString(",")).remove("label_1").remove("label_2").remove("label_3").apply()
        region=loadRegion();templates=load();capture=0;gate.reset()
    }
    fun arm(label:Int){if(region!=null){capture=label;expires=SystemClock.elapsedRealtime()+1500}}
    fun frame(frame:Mat,t:Long,ticket:SwingCoordinator.FeedbackTicket?):Int {
        try {
            if(capture!=0&&t>expires)capture=0
            if(capture==0&&!templates.ready())return 0
            val r=region?:return 0
            val x=r.left*frame.cols()/10000;val y=r.top*frame.rows()/10000
            val w=r.right*frame.cols()/10000-x;val h=r.bottom*frame.rows()/10000-y
            if(w<=0||h<=0)return 0
            val crop=Mat(frame,Rect(x,y,w,h))
            try{Imgproc.resize(crop,small,Size(24.0,12.0),0.0,0.0,Imgproc.INTER_AREA);small.get(0,0,rgba)}
            finally{crop.release()}
            for(i in 0 until 24*12)for(c in 0..2)rgb[i*3+c]=rgba[i*4+c]
            if(capture!=0){
                prefs.edit().putString("label_$capture",Base64.encodeToString(rgb,Base64.NO_WRAP)).apply()
                capture=0;templates=load();gate.reset()
                return 0
            }
            return gate.observe(ticket?.pitch?:-1,ticket?.sent?:-1,ticket?.crossing?:-1,t,templates.match(rgb))
        }catch(e:Exception){Log.w("TimingFeedback","Result read failed",e);return 0}
    }
    fun close(){small.release()}
}
