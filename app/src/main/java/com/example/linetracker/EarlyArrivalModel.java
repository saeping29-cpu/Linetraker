package com.example.linetracker;

import java.util.Arrays;
import java.util.List;

/** Screen-space arrival prior. Uses measured points only and never changes the displayed ball. */
public final class EarlyArrivalModel {
    private EarlyArrivalModel(){}
    static double eta(double y0,double y1,double dt,double target,double accel){
        double v=(y1-y0)/dt+accel*dt*.5, d=target-y1;
        if(v<=0||d<=0)return Double.NaN;
        return 2*d/(v+Math.sqrt(v*v+2*accel*d));
    }
    public static PitchForecastModel.Forecast estimate(long pitch,long[] times,float[] xs,float[] ys,double[] scores,
            double left,double right,double top,double target,BallStreak.Shape shape) {
        int n=times.length;
        if(n<2||xs.length!=n||ys.length!=n||scores.length!=n||left>=right||!Double.isFinite(target))return null;
        int j=n-1,k=j-1; long dt=times[j]-times[k];
        double dx=xs[j]-xs[k],dy=ys[j]-ys[k],d=target-ys[j];
        if(dt<12||dt>100||d<=0||dy<5||scores[j]<.65||scores[k]<.65||
                ys[0]<top-45||ys[0]>top+25||Math.abs(dx)>Math.max(5,dy*1.1))return null;
        double speed=dy/dt;
        if(speed<.12||speed>2.8)return null;
        if(n==2 && speed>=.38 && d/speed>=140)return null;
        // A measured recent acceleration, bounded by broad perspective-motion priors.
        double a=speed>=.50?.0033:.010;
        if(n>=3){
            long dt0=times[k]-times[k-1];
            double dy0=ys[k]-ys[k-1];
            if(dt0>=12&&dt0<=100&&dy0>=1){
                double measured=2*(speed-dy0/dt0)/(dt+dt0);
                if(measured>=.001&&measured<=.035)a=.35*a+.65*measured;
                else if(measured<-.006)return null;
            }
        }
        double[] candidates=new double[16]; int m=0;
        candidates[m++]=eta(ys[k],ys[j],dt,target,a);
        // Perspective/power curves: estimate time since release from the change
        // in apparent vertical displacement. A spread in possible origins and
        // powers prevents a single assumed release height from controlling input.
        for(double origin:new double[]{top-12,top-6,top,top+6}){
            double y0=ys[k]-origin,y1=ys[j]-origin;
            if(y0<3||y1<=y0)continue;
            for(double p:new double[]{1.7,2.2,2.8}){
                double q=Math.pow(y1/y0,1/p);
                double age=dt*q/(q-1);
                double e=age*(Math.pow((target-origin)/y1,1/p)-1);
                if(Double.isFinite(e)&&e>=5&&e<=220&&m<candidates.length)candidates[m++]=e;
            }
        }
        Arrays.sort(candidates,0,m);
        double e=candidates[m/2];
        // A two-point fit cannot establish the true acceleration. Blend with
        // a bounded kinematic estimate rather than trust a single power law.
        double local=eta(ys[k],ys[j],dt,target,a);
        e=(speed>=.50?0:.30)*e+(speed>=.50?1:.70)*local;
        if(!Double.isFinite(e)||e<5||e>200)return null;
        double x=xs[j]+dx/dy*d;
        double uncertainty=7+Math.min(20,2.3*d/dy);
        if(n>=3){
            double travel=ys[j]-ys[0];
            if(travel>8){
                double older=xs[0]+(xs[j]-xs[0])/travel*(target-ys[0]);
                uncertainty+=Math.min(9,Math.abs(older-x)*.5);
                x=.35*x+.65*older;
            }
        }
        if(shape!=null&&shape.length>=shape.width*1.65&&!shape.agrees(dx,dy))return null;
        var call=x-uncertainty>=left&&x+uncertainty<=right?PitchForecastModel.Call.STRIKE:
            x+uncertainty<left||x-uncertainty>right?PitchForecastModel.Call.BALL:PitchForecastModel.Call.UNCERTAIN;
        return new PitchForecastModel.Forecast(pitch,times[0],times[j],times[j]+Math.round(e),
            target,x,uncertainty,e,4,speed+a*dt*.5,a,n,call,false,x>=left&&x<=right);
    }
    /** Preserve reliable conventional fits for steady, slower trajectories.
     * The early prior is used for acceleration or before the conventional fit exists. */
    public static PitchForecastModel.Forecast select(PitchForecastModel.Forecast early,
            PitchForecastModel.Forecast conventional,long releaseId,List<BallTrackletSelector.Observation> points) {
        if(conventional!=null)conventional=conventional.withPitchId(releaseId);
        if(conventional!=null&&conventional.crossed)return conventional;
        if(early==null)return conventional;
        if(conventional==null)return early;
        if(conventional.call==PitchForecastModel.Call.BALL)return conventional;
        int n=points.size();
        if(n>=3){
            var a=points.get(n-3);var b=points.get(n-2);var c=points.get(n-1);
            double v0=(b.y-a.y)/(double)Math.max(1,b.time-a.time);
            double v1=(c.y-b.y)/(double)Math.max(1,c.time-b.time);
            if(v0>.1&&v1>.1&&Math.abs(v1-v0)<=.18*Math.max(v0,v1)&&
                    conventional.residual<=3&&conventional.observedAtMs==early.observedAtMs)
                return conventional;
        }
        return early;
    }
    static PitchForecastModel.Forecast estimate(long pitch,List<BallTrackletSelector.Observation> points,
            double left,double right,double top,double target,BallStreak.Shape shape){
        int n=points.size();long[] t=new long[n];float[] x=new float[n],y=new float[n];double[] s=new double[n];
        for(int i=0;i<n;i++){var p=points.get(i);t[i]=p.time;x[i]=p.x;y[i]=p.y;s[i]=p.score;}
        return estimate(pitch,t,x,y,s,left,right,top,target,shape);
    }
}
