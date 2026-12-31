package com.example.linetracker;

import java.util.Arrays;
import java.util.Collections;

public final class BallTrackletSelectorTest {
    private static BallTrackletSelector.Observation p(long t,int x,int y,double score) {
        return new BallTrackletSelector.Observation(t,x,y,score);
    }
    private static BallTrackletSelector.Observation feed(BallTrackletSelector s,
            BallTrackletSelector.Observation p) {
        return s.select(Collections.singletonList(p),false,false);
    }
    private static void check(boolean condition,String message) {
        if(!condition) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        BallTrackletSelector s=new BallTrackletSelector();
        check(feed(s,p(1000,60,70,.45))==null,"single point must not lock");
        check(feed(s,p(1025,62,80,.45))==null,"weak pair must not lock");
        BallTrackletSelector.Observation third=p(1050,64,90,.45);
        check(feed(s,third)==third,"return the actual measured observation");
        BallTrackletSelector.Observation weak=p(1075,66,100,.21);
        check(feed(s,weak)==weak,"allow a weak measured point near established motion");
        check(s.observations().get(s.observations().size()-1)==weak,"no synthetic position");
        check(feed(s,p(1100,66,100,.8))==null,"reject a repeated stationary point");
        check(s.select(Arrays.asList(p(1125,68,110,.8)),true,false)==null,"banner clears track");
        check(feed(s,p(1150,70,120,.8))==null,"no carry-over across banner");
        s.select(Collections.singletonList(p(1175,72,130,.8)),false,true);
        check(feed(s,p(1300,74,140,.8))==null,"stale paths must expire");
        s.reset();
        check(feed(s,p(2000,60,70,.22))==null,"weak point cannot start a track");
        check(feed(s,p(2025,62,80,.22))==null,"weak pair cannot start a track");
        check(feed(s,p(2050,64,90,.22))==null,"weak path cannot start a track");
        s.reset();
        feed(s,p(3000,60,70,.7));
        feed(s,p(3025,62,80,.7));
        check(feed(s,p(3050,64,90,.7))!=null,"strong track starts");
        System.out.println("BallTrackletSelector tests passed");
    }
}
