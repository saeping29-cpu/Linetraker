package com.example.linetracker;

import java.util.*;

/** Learns lateral projection residuals from measured screen crossing only.
 * Timing and lateral training are independent, preventing an inaccurate ETA
 * from being silently treated as a true strike label. */
public final class LateralPitchMemory {
    private static final int LIMIT=1000,K=24,D=6;
    private final ArrayDeque<Example> examples=new ArrayDeque<>();
    private final ArrayList<Pending> pending=new ArrayList<>();
    private long id=-1,lastAt=-1,serial=0;
    private double target=Double.NaN;
    private BallTrackletSelector.Observation previous;
    private record Pending(long time,double[] f,double projected){}
    private record Example(long serial,double[] f,double residual){}
    public record Estimate(double correction,double sigma){}
    public void resetPitch(){serial++;id=lastAt=-1;target=Double.NaN;previous=null;pending.clear();}
    public int size(){return examples.size();}
    static double[] feature(TemporalBallTracker.Track track,double left,double right,double target,double eta,double vx){
        var pts=track.points();int n=pts.size();if(n<2||!Double.isFinite(eta))return null;
        var end=pts.get(n-1);var a=pts.get(n-2);var first=pts.get(0);
        double recent=(end.x-a.x)/(double)Math.max(1,end.time-a.time);
        return new double[]{(end.x-(left+right)*.5)/35,vx/.30,(recent-vx)/.22,
            eta/90,(target-end.y)/100,Math.min(1.8,(end.time-first.time)/100.0)};
    }
    public Estimate estimate(double[] f){
        if(f==null||examples.size()<28)return null;
        double[] dist=new double[K];Example[] nearest=new Example[K];Arrays.fill(dist,Double.POSITIVE_INFINITY);
        for(var e:examples){
            double d=0;for(int i=0;i<D;i++){double q=f[i]-e.f[i];d+=q*q;}
            if(d>=dist[K-1])continue;
            int j=K-1;while(j>0&&d<dist[j-1]){dist[j]=dist[j-1];nearest[j]=nearest[j-1];j--;}
            dist[j]=d;nearest[j]=e;
        }
        if(nearest[7]==null||dist[7]>.65)return null;
        int n=0;double w=0,sum=0;Set<Long> unique=new HashSet<>();
        for(int i=0;i<K&&nearest[i]!=null&&dist[i]<1.1;i++){
            double a=1/(.08+dist[i]);w+=a;sum+=a*nearest[i].residual;unique.add(nearest[i].serial);n++;
        }
        if(n<8||unique.size()<4||w<=0)return null;
        double mean=sum/w,variance=0;
        for(int i=0;i<n;i++)variance+=Math.pow(nearest[i].residual-mean,2)/(.08+dist[i]);
        return new Estimate(Math.max(-18,Math.min(18,mean)),Math.sqrt(variance/w)+3);
    }
    public void observe(TemporalBallTracker.Track track,double target,double[] f,double projected){
        if(track==null)return;
        var last=track.samples.get(track.samples.size()-1).point;
        if(track.id!=id||Math.abs(target-this.target)>3){resetPitch();id=track.id;this.target=target;}
        if(last.time<=lastAt)return;
        if(previous!=null&&previous.y<target&&last.y>=target&&last.time-previous.time<=85&&last.score>=.40&&previous.score>=.40){
            double a=(target-previous.y)/(last.y-previous.y),actual=previous.x+a*(last.x-previous.x);
            for(var p:pending){
                double residual=actual-p.projected;
                if(Math.abs(residual)<=45){
                    examples.add(new Example(serial,p.f,residual));if(examples.size()>LIMIT)examples.removeFirst();
                }
            }
            pending.clear();
        }else if(last.y<target&&f!=null&&Double.isFinite(projected)&&pending.size()<10)
            pending.add(new Pending(last.time,f,projected));
        previous=last;lastAt=last.time;
    }
}
