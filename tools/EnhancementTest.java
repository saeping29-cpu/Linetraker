package com.example.linetracker;

public final class EnhancementTest {
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    public static void main(String[] args){
        FrameCaptureClock clock=new FrameCaptureClock();
        check(clock.captureMs(900_000_000L,1_000_000_000L,2000)==2000,"unverified fallback");
        clock.captureMs(920_000_000L,1_020_000_000L,2020);
        check(clock.captureMs(940_000_000L,1_040_000_000L,2040)==1940,"verified timestamp");
        check(clock.captureMs(940_000_000L,1_050_000_000L,2050)==1940,"duplicate timestamp");
        check(clock.captureMs(0,1_050_000_000L,2050)==-1 && !clock.verified(),"verified clock fails closed");
        check(clock.captureMs(960_000_000L,1_060_000_000L,2060)==-1,"reverification required");
        clock.captureMs(980_000_000L,1_080_000_000L,2080);
        check(clock.captureMs(1_000_000_000L,1_100_000_000L,2100)==2000,"clock recovered");
        clock.reset();
        check(clock.captureMs(0,1_100_000_000L,2100)==2100,"explicit reset permits fallback");
        var selector=new TentativeBallSelector();
        var weak=new BallTrackletSelector.Observation(100,60,80,.30);
        var strong=new BallTrackletSelector.Observation(100,70,90,.60);
        check(selector.select(java.util.List.of(weak,strong))==strong,"strong current observation");
        check(selector.select(java.util.List.of())==null,"no invented position");
        selector.reset();
        check(selector.select(java.util.List.of(weak))==null,"weak isolated observation");
        selector.reset();
        var a=new BallTrackletSelector.Observation(200,60,80,.60);
        var b=new BallTrackletSelector.Observation(220,60,85,.35);
        var c=new BallTrackletSelector.Observation(240,60,90,.35);
        check(selector.select(java.util.List.of(a))==a,"strong start");
        selector.select(java.util.List.of(b));
        check(selector.select(java.util.List.of(c))==c,"recover measured weak point");
        selector.reset();
        check(selector.select(java.util.List.of(c))==null,"reset removes history");
        System.out.println("Enhancement tests passed");
    }
}
