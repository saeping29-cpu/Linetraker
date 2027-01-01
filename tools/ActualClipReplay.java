package com.example.linetracker;
import java.util.*;

/** Replays three approximate, manually selected streak centers from 280.227–280.335s.
 * The reference crossing is extrapolated from the last two points, not game truth.
 */
public final class ActualClipReplay {
    static final int[] MS={227,271,335}, X={140,144,143}, Y={189,249,359};
    static final double TARGET=406*275.0/574, LEFT=65*152.0/320, RIGHT=254*152.0/320;
    static List<BallTrackletSelector.Observation> points(){
        var p=new ArrayList<BallTrackletSelector.Observation>();
        for(int i=0;i<MS.length;i++)p.add(new BallTrackletSelector.Observation(
            10000+MS[i],Math.round(X[i]*152f/320),Math.round(Y[i]*275f/574),.84));
        return p;
    }
    static String trial(int age,boolean early) {
        var pts=points(); var tracker=new ReleaseBallTracker();
        var z=new GameStrikeZoneDetector.Zone(31,92,121,211,70);
        var model=new PitchForecastModel(); var policy=new StrikeDecisionPolicy();
        PitchForecastModel.Forecast pending=null;long due=-1;
        String last="no_release";
        for(int i=0;i<pts.size();i++) {
            var p=pts.get(i); long now=p.time+age;
            if(pending!=null && due<=now && SwingDeadline.decide(pending,due+3,70)==SwingDeadline.Action.FIRE)
                return result("dispatch",due+3,pending.crossingMs,due);
            var track=tracker.select(Collections.singletonList(p),z,p.time);
            PitchForecastModel.Forecast f=null;
            if (early) {
                if(track==null)track=tracker.tentative(p.time);
                if(track!=null)f=EarlyArrivalModel.estimate(track.id,track.points,LEFT,RIGHT,z.top,TARGET,null);
            }
            if(!early && track!=null) {
                for(var q:track.points)if(q.time>model.latestObservedMs())
                    f=model.observe(q.time,q.x,q.y,q.score,LEFT,RIGHT,TARGET);
                if(f==null)f=model.earlyFallback(p.time,LEFT,RIGHT,TARGET);
            }
            if(f==null){last=track==null?"no_release":"no_forecast";continue;}
            if(f.crossed){last="crossed";pending=null;continue;}
            if(policy.evaluate(f,null,now)!=PitchForecastModel.Call.STRIKE){last="not_strike";pending=null;continue;}
            var action=SwingDeadline.decide(f,now,70);
            due=SwingDeadline.due(f,70);last=action.toString().toLowerCase(Locale.ROOT);
            if(action==SwingDeadline.Action.FIRE)return result("dispatch",now,f.crossingMs,due);
            if(action==SwingDeadline.Action.WAIT)pending=f;else pending=null;
        }
        if(pending!=null && SwingDeadline.decide(pending,due+3,70)==SwingDeadline.Action.FIRE)
            return result("dispatch",due+3,pending.crossingMs,due);
        return result(last,-1,-1,-1);
    }
    static String result(String state,long sent,long cross,long due) {
        return String.format(Locale.ROOT,"{\"state\":\"%s\",\"sent_ms\":%d,\"forecast_ms\":%d,\"due_ms\":%d}",
            state,sent<0?-1:sent-10000,cross<0?-1:cross-10000,due<0?-1:due-10000);
    }
    public static void main(String[] args){
        System.out.print("{\"reference_ms\":362,\"reference_kind\":\"extrapolated\",\"trials\":[");
        boolean first=true;
        for(int age:new int[]{0,20,33,50,70}){
            if(!first)System.out.print(",");first=false;
            System.out.printf(Locale.ROOT,"{\"age_ms\":%d,\"v17\":%s,\"v18\":%s}",age,trial(age,false),trial(age,true));
        }
        System.out.println("]}");
    }
}
