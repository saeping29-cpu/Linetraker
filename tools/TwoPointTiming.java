package com.example.linetracker;

import java.util.List;

/** Experimental two-measurement timing. Prior acceleration is in ROI grid units/ms².
 * No prediction is returned without two strong, forward-moving observations.
 */
final class TwoPointTiming {
    static PitchForecastModel.Forecast fit(List<BallTrackletSelector.Observation> p,
            long pitch,double left,double right,double target,double acceleration) {
        int n=p.size();if(n<2)return null;
        var a=p.get(n-2);var b=p.get(n-1);
        long dt=b.time-a.time;
        double dx=b.x-a.x,dy=b.y-a.y;
        if(dt<12||dt>70||a.score<.72||b.score<.72||dy<5||
           Math.abs(dx)>Math.max(4,dy*1.5)||b.y>=target)return null;
        double v=dy/dt+acceleration*dt*.5,dist=target-b.y;
        if(v<.12||v>3.5)return null;
        double eta=2*dist/(v+Math.sqrt(v*v+2*acceleration*dist));
        if(!Double.isFinite(eta)||eta<5||eta>200)return null;
        double x=b.x+dx/dy*dist;
        // Conservative margin for a two-point extrapolation.
        double uncertainty=8+Math.min(22,dist/dy*2.5);
        var call=x-uncertainty>=left&&x+uncertainty<=right?PitchForecastModel.Call.STRIKE:
            x+uncertainty<left||x-uncertainty>right?PitchForecastModel.Call.BALL:PitchForecastModel.Call.UNCERTAIN;
        long cross=b.time+Math.round(eta);
        return new PitchForecastModel.Forecast(pitch,a.time,b.time,cross,target,x,uncertainty,
            eta,3,v,acceleration,2,call,false,x>=left&&x<=right);
    }
}
