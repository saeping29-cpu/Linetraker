package com.example.linetracker;
import java.util.List;
public class EarlyArrivalModelTest {
    static void require(boolean b,String label){ if(!b)throw new AssertionError(label); }
    public static void main(String[] args){
        var z=new GameStrikeZoneDetector.Zone(31,92,121,211,70);
        var tracker=new ReleaseBallTracker();
        tracker.select(List.of(new BallTrackletSelector.Observation(227,67,90,.84)),z,227);
        require(tracker.tentative(227)==null,"one point");
        tracker.select(List.of(new BallTrackletSelector.Observation(271,68,119,.84)),z,271);
        var path=tracker.tentative(271);
        require(path!=null,"two measured points");
        var f=EarlyArrivalModel.estimate(path.id,path.points,31,121,92,194,null);
        require(f!=null&&f.call==PitchForecastModel.Call.STRIKE,"central strike");
        require(Math.abs(f.crossingMs-362)<=10,"clip crossing");
        require(SwingDeadline.decide(f,304,70)==SwingDeadline.Action.FIRE,"dispatch before crossing");
        require(SwingDeadline.decide(f,321,70)==SwingDeadline.Action.EXPIRED,"late deadline");
        var invalid=EarlyArrivalModel.estimate(1,new long[]{227,271},new float[]{67,68},new float[]{90,92},
            new double[]{.84,.84},31,121,92,194,null);
        require(invalid==null,"static rejection");
        var low=EarlyArrivalModel.estimate(1,new long[]{227,271},new float[]{67,68},new float[]{90,119},
            new double[]{.4,.84},31,121,92,194,null);
        require(low==null,"low confidence rejection");
        System.out.println("Early arrival tests passed");
    }
}
