package com.example.linetracker;

import java.util.*;

/** Bounded online residual calibration, trained only after a measured crossing.
 * No game's internal data or future coordinate is an inference input.
 * This memory is per capture session; measured line crossing is a proxy, not a hit label. */
public final class FlightPatternMemory {
    static final int MAX=512;
    private final ArrayDeque<Example> examples=new ArrayDeque<>();
    private final ArrayList<Pending> pending=new ArrayList<>();
    private long id=-1,lastAt=-1;
    private TemporalBallTracker.Sample previous;
    private double previousTarget=Double.NaN;
    static final class Pending {
        final long t;final double[] f;final double eta;
        Pending(long t,double[] f,double eta){this.t=t;this.f=f;this.eta=eta;}
    }
    static final class Example {
        final double[] f;final double correction;
        Example(double[] f,double c){this.f=f;correction=c;}
    }
    public int size(){return examples.size();}
    public void resetPitch(){pending.clear();id=lastAt=-1;previous=null;previousTarget=Double.NaN;}
    public void clear(){resetPitch();examples.clear();}
    public void observe(TemporalBallTracker.Track track,double target,double[] f,double rawEta) {
        if(track==null)return;
        var last=track.samples.get(track.samples.size()-1);var p=last.point;
        if(id!=track.id||Math.abs(target-previousTarget)>3){resetPitch();id=track.id;previousTarget=target;}
        if(p.time<=lastAt)return;
        if(previous!=null&&previous.point.y<target&&p.y>=target&&p.time-previous.point.time<=85
                &&p.x>=0&&p.score>=.45&&previous.point.score>=.45){
            double alpha=(target-previous.point.y)/(p.y-previous.point.y);
            double cross=previous.point.time+alpha*(p.time-previous.point.time);
            for(Pending item:pending){
                double actual=cross-item.t;
                if(actual>=15&&actual<=220&&Math.abs(actual-item.eta)<=100){
                    examples.add(new Example(item.f,Math.max(-65,Math.min(65,actual-item.eta))));
                    if(examples.size()>MAX)examples.removeFirst();
                }
            }
            pending.clear();
        } else if(p.y<target&&f!=null&&Double.isFinite(rawEta)&&rawEta>=20&&rawEta<=200
                &&track.samples.size()>=3&&p.score>=.50 && pending.size()<6){
            pending.add(new Pending(p.time,f.clone(),rawEta));
        }
        previous=last;lastAt=p.time;
    }
    double correction(double[] f) {
        if(f==null||examples.size()<20)return 0;
        double[] dist=new double[8],corr=new double[8];Arrays.fill(dist,Double.POSITIVE_INFINITY);
        for(Example e:examples){
            double d=0;for(int i=0;i<f.length;i++){double z=f[i]-e.f[i];d+=z*z;}
            for(int j=0;j<dist.length;j++)if(d<dist[j]){
                for(int k=dist.length-1;k>j;k--){dist[k]=dist[k-1];corr[k]=corr[k-1];}
                dist[j]=d;corr[j]=e.correction;break;
            }
        }
        if(dist[5]>.9)return 0;
        double sum=0,w=0;for(int i=0;i<dist.length;i++)if(dist[i]<1.1){
            double a=1/(.12+dist[i]);sum+=a*corr[i];w+=a;
        }
        return w>0?Math.max(-28,Math.min(28,.65*sum/w)):0;
    }
}
