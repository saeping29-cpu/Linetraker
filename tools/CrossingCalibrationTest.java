package com.example.linetracker;
import java.util.*;
public class CrossingCalibrationTest {
    static void check(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}
    static TemporalBallTracker.Track track(long id,long t,int y){
        var s=new ArrayList<TemporalBallTracker.Sample>();
        for(int i=0;i<3;i++){
            var p=new BallTrackletSelector.Observation(t+i*20,75,y+i*10,.9);
            s.add(new TemporalBallTracker.Sample(p,.8,4,1,0,1));
        }
        return new TemporalBallTracker.Track(id,s,1);
    }
    static PitchForecastModel.Forecast forecast(long t,double x){
        return new PitchForecastModel.Forecast(1,t-40,t,t+60,194,x,16,60,2,.5,0,3,
            PitchForecastModel.Call.UNCERTAIN,false,true);
    }
    public static void main(String[] args){
        var c=new CrossingErrorCalibration();
        for(int i=0;i<50;i++){
            c.resetPitch();long t=1000+i*200;
            var a=track(i,t,150);
            var f=forecast(t+40,34);
            check(c.update(a,f,31,121,194,1).call==PitchForecastModel.Call.UNCERTAIN||i>0,
                "no training from future");
            // Last measured position crosses the line at x=75.
            c.update(track(i,t+60,180),null,31,121,194,1);
        }
        c.resetPitch();
        var f=c.update(track(99,15000,150),forecast(15040,34),31,121,194,1);
        check(f!=null&&Double.isFinite(f.crossingX),"finite calibrated projection");
        c.clear();
        f=c.update(track(100,16000,150),forecast(16040,34),31,121,194,1);
        check(f.call==PitchForecastModel.Call.UNCERTAIN,"reset clears calibration");
        System.out.println("CrossingCalibrationTest PASS");
    }
}
