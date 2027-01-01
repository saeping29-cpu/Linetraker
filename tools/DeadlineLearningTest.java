package com.example.linetracker;
import java.util.*;
public class DeadlineLearningTest {
    static void check(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}
    static TemporalBallTracker.Sample sample(long t,int y,double score,double motion){
        return new TemporalBallTracker.Sample(new BallTrackletSelector.Observation(t,76,y,score),motion,3.5,1,0,1);
    }
    static TemporalBallTracker.Track track(long id,List<TemporalBallTracker.Sample> p){
        return new TemporalBallTracker.Track(id,new ArrayList<>(p),1);
    }
    public static void main(String[] args){
        var memory=new CausalPitchMemory();
        for(int pitch=0;pitch<35;pitch++){
            long t0=1000+pitch*500L;
            var p=new ArrayList<TemporalBallTracker.Sample>();
            p.add(sample(t0,95,.92,.85));
            for(int j=1;j<=5;j++){
                p.add(sample(t0+j*32,95+20*j,.92,.85));
                int before=memory.size();
                memory.observe(track(pitch,p),92,194);
                if(j<5)check(memory.size()==before,"no learning before crossing");
            }
            memory.resetPitch();
        }
        check(memory.size()>=100,"completed flight examples retained");
        var early=track(100,List.of(sample(30000,95,.9,.8),sample(30032,115,.9,.8)));
        var estimate=memory.estimate(early,92,194);
        check(estimate!=null&&Math.abs(estimate.eta-126.4)<15,"early ETA learned");
        String snapshot=memory.snapshot();
        var restored=new CausalPitchMemory();
        check(restored.restore(snapshot)&&restored.size()==memory.size(),"valid snapshot round-trip");
        check(Math.abs(restored.estimate(early,92,194).eta-estimate.eta)<.00001,"restored prediction");
        check(!restored.restore("CPM1\n999 NaN 0 0 0 0 0 0\n")&&restored.size()==memory.size(),"reject malformed snapshot atomically");
        check(PitchEvidenceGuard.allows(early,2),"strong real measurements");
        var weak=track(101,List.of(sample(30000,95,.38,.32),sample(30032,115,.40,.40)));
        check(!PitchEvidenceGuard.allows(weak,2),"weak background evidence");
        var engine=new DeadlineLearningEngine();
        check(engine.restore(snapshot),"engine restores model");
        var f=engine.forecast(early,31,121,92,194);
        check(f!=null&&f.call==PitchForecastModel.Call.STRIKE,"learned central strike");
        var smoother=new DeadlineAwareStabilizer();
        var a=smoother.update(f,100,30035,70);
        check(a.forecast!=null,"initial reservation");
        var third=track(100,List.of(sample(30000,95,.9,.8),sample(30032,115,.9,.8),sample(30064,155,.9,.8)));
        var g=engine.forecast(third,31,121,92,194);
        check(g!=null,"third-point forecast");
        var b=smoother.update(g.withCall(PitchForecastModel.Call.STRIKE),100,30065,70);
        check(b.forecast!=null&&b.forecast.crossingMs==g.crossingMs,"new measurement corrects reservation");
        check(smoother.update(g.withCall(PitchForecastModel.Call.BALL),100,30066,70).forecast==null,"ball cancels");
        restored.clear();check(restored.size()==0,"manual clear");
        System.out.println("DeadlineLearningTest PASS");
    }
}
