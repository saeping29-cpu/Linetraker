package com.example.linetracker;
import java.util.*;
public class MotionTtcTest {
    static void check(boolean b,String s){if(!b)throw new AssertionError(s);}
    static void dot(float[] a,int w,int x,int y){a[y*w+x]=220;}
    public static void main(String[] args){
        int w=40,h=60;float[] a=new float[w*h],b=new float[w*h],c=new float[w*h],
            dog=new float[w*h],out=new float[w*h];
        dot(a,w,20,30);dot(b,w,20,26);dot(c,w,20,23);dog[30*w+20]=8;
        var attention=new TemporalMotionAttention();
        attention.map(a,b,c,dog,w,h,out);
        check(attention.support(out,w,20,30)>.5,"moving dot with historical support");
        attention.map(a,a,a,dog,w,h,out);
        check(attention.support(out,w,20,30)==0,"static dot suppressed");
        attention.map(a,null,null,dog,w,h,out);
        check(attention.support(out,w,20,30)==0,"missing history safe");
        var tracker=new TemporalBallTracker(false,true);
        var z=new GameStrikeZoneDetector.Zone(31,92,121,211,70);
        for(int i=0;i<4;i++){
            var p=new BallTrackletSelector.Observation(100+i*25,76,92+i*7,.9);
            var s=new TemporalBallTracker.Sample(p,.8,4,1,0,1);
            var t=tracker.update(List.of(s),z,p.time);
            if(i>=1)check(t!=null&&t.samples.size()>=2,"multi-path forward tracking");
        }
        var ttc=new OrdinalTtcModel();
        check(Double.isNaN(ttc.probabilityWithin(null,0,20))||ttc.probabilityWithin(null,0,20)==0,"no forecast");
        PitchForecastModel.Forecast last=null;
        for(int i=0;i<40;i++){
            ttc.resetPitch();long t=1000+i*200;
            var p1=new BallTrackletSelector.Observation(t,76,150,.9);
            var p2=new BallTrackletSelector.Observation(t+20,76,165,.9);
            var p3=new BallTrackletSelector.Observation(t+60,76,195,.9);
            var sa=new TemporalBallTracker.Sample(p1,.8,4,1,0,1);
            var sb=new TemporalBallTracker.Sample(p2,.8,4,1,0,1);
            var sc=new TemporalBallTracker.Sample(p3,.8,4,1,0,1);
            var f=new PitchForecastModel.Forecast(i,t,t+20,t+30,194,76,8,10,2,.5,0,2,
                PitchForecastModel.Call.STRIKE,false,true);
            last=ttc.update(new TemporalBallTracker.Track(i,List.of(sa,sb),1),f,194);
            ttc.update(new TemporalBallTracker.Track(i,List.of(sa,sb,sc),1),null,194);
        }
        check(last!=null&&last.crossingMs>last.observedAtMs+10,"measured residual corrects timing");
        ttc.clear();System.out.println("MotionTtcTest PASS");
    }
}
