package com.example.linetracker

import android.content.Context
import android.graphics.Rect as AndroidRect
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.File

/** Access on the vision handler only. Saves independently observed result labels. */
class AutoResultCollector(private val context: Context) {
    private val prefs=context.getSharedPreferences("result_templates",Context.MODE_PRIVATE)
    private val gate=PitchResultGate()
    private val small=Mat()
    private val bytes=ByteArray(ResultTemplate.N)
    private var templates=load()
    private var rect=loadRect()
    private var capture=0
    private var captureUntil=0L
    private var pending: JSONObject?=null
    private var completedId=-1L
    private var pendingId=-1L
    private var pendingCross=-1L
    private var sampleCount=0
    private val session=System.currentTimeMillis().toString()
    private var writer: java.io.BufferedWriter?=null
    private var count=0
    private val file=File(context.filesDir,"AutoResults_$session.jsonl")

    private fun load(): ResultTemplate {
        fun get(key:String)=try { prefs.getString(key,null)?.let { Base64.decode(it,Base64.NO_WRAP) } } catch (_:Exception){null}
        return ResultTemplate(get("ball"),get("strike"))
    }
    private fun loadRect(): AndroidRect? {
        val v=prefs.getString("rect",null)?.split(",")?.mapNotNull { it.toIntOrNull() } ?: return null
        if(v.size!=4||v[0]<0||v[1]<0||v[2]>10000||v[3]>10000||v[2]<=v[0]||v[3]<=v[1])return null
        return AndroidRect(v[0],v[1],v[2],v[3])
    }
    fun setRegion(l:Float,t:Float,r:Float,b:Float){
        val x0=(l*10000).toInt();val y0=(t*10000).toInt()
        val x1=(r*10000).toInt();val y1=(b*10000).toInt()
        if(x1-x0<100||y1-y0<100)return
        prefs.edit().putString("rect","$x0,$y0,$x1,$y1").remove("ball").remove("strike").apply()
        rect=loadRect();templates=load();capture=0;gate.reset()
    }
    fun armCapture(label:Int){
        if(rect==null)return
        capture=label;captureUntil=SystemClock.elapsedRealtime()+1500
    }
    fun isReady()=rect!=null&&templates.ready()
    private fun extract(frame:Mat):Boolean {
        val r=rect?:return false
        val x0=r.left*frame.cols()/10000;val y0=r.top*frame.rows()/10000
        val x1=r.right*frame.cols()/10000;val y1=r.bottom*frame.rows()/10000
        if(x1<=x0||y1<=y0)return false
        val crop=Mat(frame,Rect(x0,y0,x1-x0,y1-y0))
        try {
            Imgproc.resize(crop,small,Size(ResultTemplate.W.toDouble(),ResultTemplate.H.toDouble()),0.0,0.0,Imgproc.INTER_AREA)
            // RGBA source, keep RGB channels.
            val rgba=ByteArray(ResultTemplate.W*ResultTemplate.H*4)
            small.get(0,0,rgba)
            for(i in 0 until ResultTemplate.W*ResultTemplate.H)for(c in 0..2)bytes[i*3+c]=rgba[i*4+c]
            return true
        } finally {crop.release()}
    }
    fun frame(frame:Mat,now:Long,hit:BallDetectionResult?){
        try {
            if(capture!=0&&now>captureUntil)capture=0
            if((capture!=0||templates.ready())&&extract(frame)){
                if(capture!=0){
                    val key=if(capture==1)"ball" else "strike"
                    prefs.edit().putString(key,Base64.encodeToString(bytes,Base64.NO_WRAP)).apply()
                    capture=0;templates=load();gate.reset()
                    Log.i("AutoResults","Template captured; ready=${templates.ready()}")
                    return
                }
                val f=hit?.forecast
                if(hit?.releaseTracked==true && f!=null && f.pitchId!=completedId && !f.crossed && f.etaMs in 0.0..160.0){
                    if(pendingId!=f.pitchId){
                        flushUnknown()
                        gate.disarm()
                    }
                    if(gate.pitch(f.pitchId,f.crossingMs,now) && pendingId!=f.pitchId){
                        pendingId=f.pitchId;pending=JSONObject().apply {
                            put("session_id",session);put("pitch_id",f.pitchId)
                            put("first_elapsed_ms",f.firstMs);put("samples",JSONArray())
                        }
                        sampleCount=0
                    }
                    if(pendingId==f.pitchId) {
                    pendingCross=f.crossingMs
                    val row=JSONObject().apply {
                        put("t_ms",now)
                        val observed=hit.observations.lastOrNull()
                        if(observed!=null){put("roi_x",observed.roiX.toDouble());put("roi_y",observed.roiY.toDouble())}
                        put("screen_x",hit.x.toDouble());put("screen_y",hit.y.toDouble())
                        put("eta_ms",f.etaMs);put("crossing_ms",f.crossingMs)
                        if(f.rawStrikeProbability.isFinite())put("raw_probability",f.rawStrikeProbability)
                        hit.streak?.let { if(it.diameter.isFinite())put("diameter",it.diameter)
                            put("length",it.length);put("width",it.width) }
                    }
                    if(sampleCount<30){pending?.getJSONArray("samples")?.put(row);sampleCount++}
                    if(f.rawStrikeProbability.isFinite() && f.etaMs in 65.0..95.0 && pending?.has("calibration")!=true){
                        pending?.put("calibration",JSONObject().put("raw_probability",f.rawStrikeProbability).put("eta_ms",f.etaMs))
                    }
                    }
                }
                val label=gate.update(templates.match(bytes),now)
                if(label!=0&&pending!=null&&gate.matches(pendingId)){
                    pending?.put("actual_strike",if(label==2)1 else 0)
                    pending?.put("label_source","user_calibrated_result_template")
                    writePending()
                }
            }
            if(pending!=null&&now>pendingCross+1600)flushUnknown()
        } catch(e:Exception){Log.w("AutoResults","Collection failed",e)}
    }
    private fun writePending(){
        val row=pending?:return
        try {
            if(writer==null)writer=file.bufferedWriter()
            writer!!.write(row.toString());writer!!.newLine();writer!!.flush();count++
        } catch(e:Exception){Log.w("AutoResults","Write failed",e)}
        completedId=pendingId;pending=null;pendingId=-1;sampleCount=0
    }
    private fun flushUnknown(){
        pending?.put("actual_strike",JSONObject.NULL)
        pending?.put("label_source","unknown")
        writePending()
    }
    fun snapshot():File? {
        try { writer?.flush() } catch(_:Exception){return null}
        if(count==0||!file.exists())return null
        val copy=File(context.cacheDir,"AutoResults_${session}_${System.currentTimeMillis()}.jsonl")
        return try{file.copyTo(copy,overwrite=false);copy}catch(_:Exception){null}
    }
    fun close():File?{
        flushUnknown()
        try{writer?.close()}catch(_:Exception){}
        writer=null;small.release()
        return if(count>0&&file.exists())file else null
    }
}
