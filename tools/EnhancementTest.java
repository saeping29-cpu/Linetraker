package com.example.linetracker;

public final class EnhancementTest {
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    public static void main(String[] args){
        double[] flat={.5,.5,.5,.5,.5,.5,.5,.5,.5};
        var center=BallHeatmapRefiner.center(10,20,flat);
        check(center.x==10 && center.y==20,"flat map must not drift");
        double[] right={.1,.1,.45,.1,.6,.55,.1,.1,.45};
        center=BallHeatmapRefiner.center(10,20,right);
        check(center.x>10 && center.x<=10.75 && Math.abs(center.y-20)<.001,"bounded right shift");
        right[2]=1;
        center=BallHeatmapRefiner.center(10,20,right);
        check(center.x==10 && center.y==20,"reject competing peak");
        right[2]=Double.NaN;
        check(BallHeatmapRefiner.center(10,20,right).x==10,"invalid map");
        FrameCaptureClock clock=new FrameCaptureClock();
        check(clock.captureMs(900_000_000L,1_000_000_000L,2000)==2000,"unverified fallback");
        clock.captureMs(920_000_000L,1_020_000_000L,2020);
        check(clock.captureMs(940_000_000L,1_040_000_000L,2040)==1940,"verified timestamp");
        check(clock.captureMs(940_000_000L,1_050_000_000L,2050)==1940,"duplicate timestamp");
        check(clock.captureMs(0,1_050_000_000L,2050)==2050 && !clock.verified(),"invalid clock reset");
        System.out.println("Enhancement tests passed");
    }
}
