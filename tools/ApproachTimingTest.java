package com.example.linetracker;

public final class ApproachTimingTest {
    static void check(boolean b,String m){if(!b)throw new AssertionError(m);}
    public static void main(String[] args){
        // y = 100 + .2t + .005t², increasing speed, known crossing.
        double target=180, t=40;
        double eta=ApproachTiming.acceleratedEta(0,100,20,106,40,116,target);
        double trueEta=(-.2+Math.sqrt(.04+4*.005*80))/.01-t;
        check(Math.abs(eta-trueEta)<1e-6,"accelerated ETA");
        check(Double.isNaN(ApproachTiming.acceleratedEta(0,100,20,110,40,120,180)),"constant velocity not modified");
        check(Double.isNaN(ApproachTiming.acceleratedEta(0,100,20,100,40,120,180)),"static then jump rejected");
        check(ApproachTiming.blend(100,40,true)<ApproachTiming.blend(100,40,false),"image support");
        float[] im=new float[152*275];java.util.Arrays.fill(im,70);
        for(int y=111;y<=129;y++)for(int x=73;x<=79;x++) im[y*152+x]=235;
        BallStreak.Shape shape=new BallStreak().measure(im,152,275,76,120);
        check(shape!=null&&shape.agrees(0,10)&&!shape.agrees(10,0),"vertical streak");
        java.util.Arrays.fill(im,235);
        check(new BallStreak().measure(im,152,275,76,120)==null,"uniform white rejected");
        System.out.println("ApproachTimingTest PASS");
    }
}
