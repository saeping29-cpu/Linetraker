package com.example.linetracker;

import java.util.List;

/** Experimental prior, deliberately kept out of the Android app until calibrated on real footage.
 * Fits y=b+A(t-t0)^p to measured release points. b is a fixed screen-space prior.
 */
final class PerspectiveExperiment {
    static PitchForecastModel.Forecast fit(List<BallTrackletSelector.Observation> pts,
            long pitch, double left,double right,double target,double base) {
        int n=pts.size();if(n<3)return null;
        int start=Math.max(0,n-6);
        var first=pts.get(start);var last=pts.get(n-1);
        if(last.time-first.time<20 || last.y-first.y<4 || last.y>=target)return null;
        double best=Double.POSITIVE_INFINITY,bestP=0,bestLag=0,bestA=0,bestLoss=0;
        for(double p=1.5;p<=3.001;p+=.05)for(double lag=1;lag<=100;lag+=2) {
            double xy=0,xx=0;
            for(int i=start;i<n;i++){
                var o=pts.get(i);
                double v=Math.pow((o.time-first.time+lag)/100.0,p);
                xy+=v*(o.y-base);xx+=v*v;
            }
            if(xx<1e-9)continue;
            double a=xy/xx;if(a<=0)continue;
            double loss=0;
            for(int i=start;i<n;i++){
                var o=pts.get(i);
                double pred=base+a*Math.pow((o.time-first.time+lag)/100.0,p);
                double e=pred-o.y;loss+=e*e;
            }
            double objective=loss+Math.pow((p-2.25)/.7,2)+Math.pow((lag-18)/45,2);
            if(objective<best){best=objective;bestP=p;bestLag=lag;bestA=a;bestLoss=loss;}
        }
        if(!Double.isFinite(best) || bestLoss/(n-start)>9)return null;
        double cross=first.time-bestLag+100*Math.pow((target-base)/bestA,1/bestP);
        if(!Double.isFinite(cross)||cross-last.time<1||cross-last.time>250)return null;
        double sy=0,sx=0;
        for(int i=start;i<n;i++){sy+=pts.get(i).y;sx+=pts.get(i).x;}
        sy/=(n-start);sx/=(n-start);
        double yy=0,yx=0;
        for(int i=start;i<n;i++){double dy=pts.get(i).y-sy;yy+=dy*dy;yx+=dy*(pts.get(i).x-sx);}
        if(yy<8)return null;
        double x=sx+yx/yy*(target-sy);
        double uncertainty=Math.max(6,Math.sqrt(bestLoss/(n-start))+6+(target-last.y)*.025);
        var call=x-uncertainty>=left&&x+uncertainty<=right?PitchForecastModel.Call.STRIKE:
            x+uncertainty<left||x-uncertainty>right?PitchForecastModel.Call.BALL:PitchForecastModel.Call.UNCERTAIN;
        long crossing=Math.round(cross);
        return new PitchForecastModel.Forecast(pitch,first.time,last.time,crossing,target,x,uncertainty,
            crossing-last.time,Math.sqrt(bestLoss/(n-start)),.5,0,n-start,call,false,x>=left&&x<=right);
    }
}
