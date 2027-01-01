package com.example.linetracker;

import java.util.*;

/** Online time-to-crossing calibration. Each completed measured crossing
 * contributes at most one residual per horizon bucket per pitch. The
 * empirical CDF answers bounded-time queries and selects a time window.
 * No game-engine timing or true strike labels are available here. */
public final class OrdinalTtcModel {
    private static final int BINS=5, RANGE=60, STEP=5, N=2*RANGE/STEP+1;
    private final ArrayDeque<Integer>[] errors;
    private final Map<Integer,Long> pending=new HashMap<>();
    private long id=-1,last=-1;
    private double target=Double.NaN;
    private BallTrackletSelector.Observation prev;
    @SuppressWarnings("unchecked")
    public OrdinalTtcModel(){
        errors=(ArrayDeque<Integer>[])new ArrayDeque<?>[BINS*2];
        for(int i=0;i<errors.length;i++)errors[i]=new ArrayDeque<>();
    }
    public void resetPitch(){id=last=-1;target=Double.NaN;prev=null;pending.clear();}
    public void clear(){for(var q:errors)q.clear();resetPitch();}
    private int bucket(PitchForecastModel.Forecast f){
        int b=f.etaMs<40?0:f.etaMs<65?1:f.etaMs<95?2:f.etaMs<140?3:4;
        return b*2+(f.samples>=4?1:0);
    }
    /** Empirical CDF at a residual threshold, from quantized residuals. */
    private double cdf(ArrayDeque<Integer> q,int threshold){
        if(q.isEmpty())return 0;
        int n=0;for(int e:q)if(e<=threshold)n++;
        return n/(double)q.size();
    }
    public double probabilityWithin(PitchForecastModel.Forecast f,long now,int ms){
        if(f==null||f.crossed||ms<0)return 0;
        var q=errors[bucket(f)];
        if(q.size()<16)return Double.NaN;
        return cdf(q,(int)Math.min(1000,Math.max(-1000,now+ms-f.crossingMs)));
    }
    public PitchForecastModel.Forecast update(TemporalBallTracker.Track tr,
            PitchForecastModel.Forecast f,double line){
        if(tr==null)return f;
        var p=tr.samples.get(tr.samples.size()-1).point;
        if(id!=tr.id||Math.abs(target-line)>3){resetPitch();id=tr.id;target=line;}
        if(p.time<=last)return f;
        if(prev!=null&&prev.y<line&&p.y>=line&&p.time-prev.time<=85&&prev.score>=.4&&p.score>=.4){
            double cross=prev.time+(line-prev.y)/(p.y-prev.y)*(p.time-prev.time);
            for(var e:pending.entrySet()){
                int residual=(int)Math.round(cross-e.getValue());
                if(Math.abs(residual)<=RANGE){
                    int quantized=(int)Math.round(residual/(double)STEP)*STEP;
                    var q=errors[e.getKey()];q.addLast(quantized);
                    if(q.size()>240)q.removeFirst();
                }
            }
            pending.clear();
        }else if(p.y<line&&f!=null&&!f.crossed&&f.etaMs>=8&&f.etaMs<=200){
            // Record only the first forecast in each bucket for this pitch.
            pending.putIfAbsent(bucket(f),f.crossingMs);
        }
        prev=p;last=p.time;
        if(f==null||f.crossed||f.call!=PitchForecastModel.Call.STRIKE)return f;
        var q=errors[bucket(f)];
        if(q.size()<16)return f;
        double base=cdf(q,20)-cdf(q,-21),best=base;int shift=0;
        for(int s=-20;s<=20;s+=5){
            double mass=cdf(q,s+20)-cdf(q,s-21);
            // Penalize large changes when evidence is sparse.
            double utility=mass-Math.abs(s)/200.0;
            if(utility>best+.05){best=utility;shift=s;}
        }
        if(shift==0||f.crossingMs+shift<=f.observedAtMs)return f;
        return f.withCrossing(f.crossingMs+shift);
    }
}
