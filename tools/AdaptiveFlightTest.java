package com.example.linetracker;
import java.util.*;
public class AdaptiveFlightTest {
    static void check(boolean condition,String why){if(!condition)throw new AssertionError(why);}
    static TemporalBallTracker.Sample sample(long t,int x,int y,double score,double motion){
        return new TemporalBallTracker.Sample(new BallTrackletSelector.Observation(t,x,y,score),motion,3.5,1,0,1);
    }
    static TemporalBallTracker.Track track(long id,TemporalBallTracker.Sample... p){
        return new TemporalBallTracker.Track(id,new ArrayList<>(Arrays.asList(p)),1);
    }
    public static void main(String[] args){
        var z=new GameStrikeZoneDetector.Zone(31,92,121,211,70);
        var tt=new TemporalBallTracker();
        check(tt.update(List.of(sample(100,75,90,.90,.8)),z,100)==null,"one frame is insufficient");
        var t=tt.update(List.of(sample(125,75,97,.86,.8)),z,125);
        check(t!=null&&t.points().size()==2,"strong two-frame chain");
        long id=t.id;
        t=tt.update(List.of(sample(150,76,109,.35,.8)),z,150);
        check(t!=null&&t.id==id,"weak observation recovery");
        check(t.points().get(t.points().size()-1).y==109,"actual point not extrapolated");
        check(tt.update(List.of(),z,175)==null,"missing frames do not invent position");
        tt.reset();
        for(int k=0;k<8;k++)check(tt.update(List.of(sample(300+k*25,75,90,.95,.08)),z,300+k*25)==null,"static background");
        tt.reset();
        for(int k=0;k<8;k++)check(tt.update(List.of(sample(600+k*25,75,90+k*3,.48,.40)),z,600+k*25)==null,"weak background path");
        float[] curr=new float[152*275],old=new float[curr.length];
        for(int y=89;y<=91;y++)for(int x=74;x<=76;x++)curr[y*152+x]=200;
        check(TemporalCandidateMap.motion(curr,old,null,152,275,75,90)>.8,"temporal rise");
        check(TemporalCandidateMap.motion(curr,curr,curr,152,275,75,90)==0,"static temporal map");
        var engine=new AdaptiveTimingEngine();
        var b1=sample(1000,76,95,.90,.8);var b2=sample(1040,76,120,.90,.8);
        var f=engine.forecast(track(1,b1,b2),31,121,92,194);
        check(f!=null&&f.call==PitchForecastModel.Call.STRIKE&&f.crossingMs>1040,"central prediction");
        check(engine.trainingExamples()==0,"no training from unobserved crossing");
        var b3=sample(1080,76,145,.90,.8);var b4=sample(1120,76,170,.90,.8);
        f=engine.forecast(track(1,b1,b2,b3),31,121,92,194);
        check(f!=null&&Math.abs(f.crossingMs-1158)<50,"slow steady estimate");
        engine.forecast(track(1,b1,b2,b3,b4),31,121,92,194);
        var b5=sample(1160,76,195,.90,.8);
        f=engine.forecast(track(1,b1,b2,b3,b4,b5),31,121,92,194);
        check(f!=null&&f.crossed&&SwingDeadline.decide(f,1160,70)!=SwingDeadline.Action.FIRE,"observed crossing never dispatches");
        check(engine.trainingExamples()>0,"training only after measured crossing");
        engine.resetPitch();
        check(engine.trainingExamples()>0,"scene reset preserves session training");
        System.out.println("AdaptiveFlightTest PASS");
    }
}
