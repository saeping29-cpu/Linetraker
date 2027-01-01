package com.example.linetracker;

import java.util.*;

/** Experimental local residual calibration for screen-line crossing X.
 * Each residual is added only after an observed crossing on the same track. */
public final class CrossingErrorCalibration {
    private static final int LIMIT=1200,K=48;
    private record Pending(long t,double x,double[] f){}
    private record Example(long id,double[] f,double error){}
    public record Interval(double bias,double radius){}
    private final ArrayDeque<Example> examples=new ArrayDeque<>();
    private final ArrayList<Pending> pending=new ArrayList<>();
    private long id=-1,serial=0,last=-1;
    private double target=Double.NaN;
    private BallTrackletSelector.Observation prev;
    public void clear(){examples.clear();resetPitch();}
    public void resetPitch(){serial++;id=last=-1;target=Double.NaN;prev=null;pending.clear();}
    private double[] features(TemporalBallTracker.Track tr,PitchForecastModel.Forecast f){
        var p=tr.points();int n=p.size();if(n<2||f==null||f.crossed)return null;
        var a=p.get(0);var b=p.get(n-1);var c=p.get(n-2);
        double dt=b.time-a.time;if(dt<12)return null;
        double vx=(b.x-a.x)/dt,vy=(b.y-a.y)/dt;
        double recent=(b.x-c.x)/(double)Math.max(1,b.time-c.time);
        return new double[]{(b.x-76)/35,vx/.28,(recent-vx)/.20,
            f.etaMs/85,(b.y-a.y)/45,Math.min(6,n)/4.0};
    }
    private Interval estimate(double[] f){
        if(f==null||examples.size()<40)return null;
        double[] dist=new double[K];Arrays.fill(dist,Double.POSITIVE_INFINITY);
        Example[] near=new Example[K];
        for(var e:examples){
            double d=0;for(int j=0;j<f.length;j++){double q=f[j]-e.f[j];d+=q*q;}
            if(d>=dist[K-1])continue;
            int i=K-1;while(i>0&&d<dist[i-1]){dist[i]=dist[i-1];near[i]=near[i-1];i--;}
            dist[i]=d;near[i]=e;
        }
        if(near[11]==null||dist[11]>.85)return null;
        ArrayList<Example> selected=new ArrayList<>();Set<Long> ids=new HashSet<>();
        for(int i=0;i<K&&near[i]!=null&&dist[i]<1.25;i++){selected.add(near[i]);ids.add(near[i].id);}
        if(ids.size()<6)return null;
        double[] errors=new double[selected.size()];
        for(int i=0;i<errors.length;i++)errors[i]=selected.get(i).error;
        Arrays.sort(errors);
        double median=errors[errors.length/2];
        double[] deviation=new double[errors.length];
        for(int i=0;i<errors.length;i++)deviation[i]=Math.abs(errors[i]-median);
        Arrays.sort(deviation);
        double radius=deviation[Math.min(deviation.length-1,(int)Math.ceil(.90*deviation.length)-1)]+3;
        return new Interval(Math.max(-15,Math.min(15,median)),Math.max(6,Math.min(55,radius)));
    }
    public PitchForecastModel.Forecast update(TemporalBallTracker.Track tr,PitchForecastModel.Forecast f,
            double left,double right,double line,int mode){
        if(tr==null)return f;
        var p=tr.samples.get(tr.samples.size()-1).point;
        if(tr.id!=id||Math.abs(line-target)>3){resetPitch();id=tr.id;target=line;}
        if(p.time<=last)return f;
        if(prev!=null&&prev.y<line&&p.y>=line&&p.time-prev.time<=85&&p.score>=.4&&prev.score>=.4){
            double x=prev.x+(line-prev.y)/(p.y-prev.y)*(p.x-prev.x);
            for(var q:pending)if(Math.abs(x-q.x)<=60){
                examples.add(new Example(serial,q.f,x-q.x));
                if(examples.size()>LIMIT)examples.removeFirst();
            }
            pending.clear();
        }else if(p.y<line&&f!=null&&!f.crossed&&f.etaMs>0&&pending.size()<10){
            double[] feat=features(tr,f);
            if(feat!=null&&Double.isFinite(f.crossingX))pending.add(new Pending(p.time,f.crossingX,feat));
        }
        prev=p;last=p.time;
        if(f==null||f.crossed||f.call==PitchForecastModel.Call.BALL)return f;
        Interval in=estimate(features(tr,f));
        if(in==null)return f;
        double x=f.crossingX+in.bias;
        double radius=in.radius;
        // A larger margin is required with fewer measured points.
        if(f.samples==2)radius+=mode==1?4:8;
        if(mode==2)radius=Math.max(radius,f.xUncertainty*.75);
        if(mode==3){x=f.crossingX;radius=Math.max(radius,f.xUncertainty*.85);}
        var call=x-radius>=left&&x+radius<=right?PitchForecastModel.Call.STRIKE:
            x+radius<left||x-radius>right?PitchForecastModel.Call.BALL:PitchForecastModel.Call.UNCERTAIN;
        if(f.call==PitchForecastModel.Call.STRIKE&&call==PitchForecastModel.Call.UNCERTAIN&&mode==1)return f;
        return new PitchForecastModel.Forecast(f.pitchId,f.firstMs,f.observedAtMs,f.crossingMs,f.targetY,
            x,radius,f.etaMs,f.residual,f.velocityY,f.accelerationY,f.samples,call,false,x>=left&&x<=right);
    }
}
