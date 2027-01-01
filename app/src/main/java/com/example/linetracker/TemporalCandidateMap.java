package com.example.linetracker;

import java.util.*;

/** TrackNet-inspired background/temporal heat map evaluated only at detector peaks.
 * Three causal frames, no network or future frames. Retains the original scores. */
public final class TemporalCandidateMap {
    private final BallStreak blur=new BallStreak();
    private static double clamp(double x,double lo,double hi){return Math.max(lo,Math.min(hi,x));}
    static double motion(float[] current,float[] prev,float[] prev2,int w,int h,int x,int y){
        if(prev==null||x<2||y<2||x>=w-2||y>=h-2)return 0;
        double rise=0,contrast=0;int n=0;
        for(int dy=-1;dy<=1;dy++)for(int dx=-1;dx<=1;dx++){
            int k=(y+dy)*w+x+dx;
            double back=prev2==null?prev[k]:Math.min(prev[k],prev2[k]);
            rise+=Math.max(0,current[k]-back);
            contrast+=Math.max(0,current[k]-prev[k]);n++;
        }
        return clamp((.65*contrast+.35*rise)/n/28,0,1);
    }
    /** Shape is computed for only the most promising candidates. */
    public List<TemporalBallTracker.Sample> build(List<BallTrackletSelector.Observation> candidates,
            float[] gray,float[] prev,float[] prev2,int w,int h){
        return build(candidates,gray,prev,prev2,w,h,null);
    }
    public List<TemporalBallTracker.Sample> build(List<BallTrackletSelector.Observation> candidates,
            float[] gray,float[] prev,float[] prev2,int w,int h,float[] attention){
        ArrayList<TemporalBallTracker.Sample> out=new ArrayList<>();
        for(var p:candidates){
            double m=motion(gray,prev,prev2,w,h,p.x,p.y);
            if(attention!=null){
                double a=attention[p.y*w+p.x];
                if(a>.15)m=Math.max(m,Math.min(1,.15+.85*a));
            }
            if(m>=.10 && p.score>=.20)out.add(new TemporalBallTracker.Sample(p,m,Double.NaN,0,Double.NaN,Double.NaN));
        }
        out.sort(Comparator.comparingDouble(TemporalBallTracker.Sample::evidence).reversed());
        if(out.size()>48)out.subList(48,out.size()).clear();
        for(int i=0;i<Math.min(12,out.size());i++){
            var a=out.get(i);var p=a.point;
            var s=blur.measure(gray,w,h,p.x,p.y);
            if(s!=null)out.set(i,new TemporalBallTracker.Sample(p,a.motion,
                s.usableDiameter()?s.diameter:Double.NaN,s.length/Math.max(1,s.width),s.axisX,s.axisY));
        }
        return out;
    }
}
