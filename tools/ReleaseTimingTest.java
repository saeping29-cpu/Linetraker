package com.example.linetracker;

import java.util.Arrays;
import java.util.Collections;

public final class ReleaseTimingTest {
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    static BallTrackletSelector.Observation point(long t,int x,int y,double s){
        return new BallTrackletSelector.Observation(t,x,y,s);
    }
    public static void main(String[] args){
        GameStrikeZoneDetector.Zone z=new GameStrikeZoneDetector.Zone(45,85,108,225,70);
        ReleaseBallTracker r=new ReleaseBallTracker();
        for(int i=0;i<5;i++){
            long t=1000+16*i;
            ReleaseBallTracker.Result a=r.select(Arrays.asList(
                point(t,76+i,75+4*i,.74),point(t,100,180,.98),point(t,65,80,.90)),z,t);
            if(i<2)check(a==null,"no lock before three observations");
            if(i==2)check(a!=null && a.points.size()==3,"release track starts from measured points");
            if(i==4)check(a!=null && a.points.get(a.points.size()-1).y==91,"track continues");
        }
        r.select(Collections.emptyList(),z,1120);
        check(r.locked(),"brief missing frame retains lock");
        r.select(Collections.emptyList(),z,1220);
        check(!r.locked(),"stale lock expires");
        r.reset();
        for(int i=0;i<6;i++)
            check(r.select(Collections.singletonList(point(2000+16*i,75,90,.95)),z,2000+16*i)==null,
                "static high-score object is not a release");
        r.reset();
        for(int i=0;i<4;i++)
            check(r.select(Collections.singletonList(point(3000+16*i,75,175+4*i,.95)),z,3000+16*i)==null,
                "late object outside release area cannot seed");
        PitchForecastModel m=new PitchForecastModel();
        PitchForecastModel.Forecast f=null;
        for(int i=0;i<4;i++)f=m.observe(4000+16*i,75,80+10*i,.9,45,108,190);
        PitchForecastModel.Preview p=m.preview(4048,45,108,190);
        check(p!=null && p.strikeProbability>.9 && p.crossingMs>4048,"early strike preview");
        check(m.preview(4050,45,108,190)==null,"no stale preview");
        check(f!=null,"full forecast");
        SwingDeadline.Plan plan=SwingDeadline.plan(f,70,4060);
        check(plan.crossingMs==f.crossingMs && plan.inputDelayMs==70 &&
            plan.dispatchMs==f.crossingMs-70 && plan.frameAgeMs==12,"separate timing components");
        check(SwingDeadline.decide(f,plan.dispatchMs-1,70)==SwingDeadline.Action.WAIT,"wait before dispatch");
        check(SwingDeadline.decide(f,plan.dispatchMs,70)==SwingDeadline.Action.FIRE,"fire at dispatch");
        m.reset();
        for(int i=0;i<4;i++)m.observe(5000+16*i,140,80+10*i,.9,45,108,190);
        p=m.preview(5048,45,108,190);
        check(p!=null && p.strikeProbability<.1,"outside preview");
        System.out.println("ReleaseTimingTest PASS");
    }
}
