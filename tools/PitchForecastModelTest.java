package com.example.linetracker;

public final class PitchForecastModelTest {
    private static final double L=28.5,R=123.5,Y=194;
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    private static PitchForecastModel.Forecast feed(PitchForecastModel m,long t,double x,double y){
        return m.observe(t,x,y,.90,L,R,Y);
    }
    public static void main(String[] args){
        PitchForecastModel m=new PitchForecastModel();
        check(feed(m,1000,70,125)==null,"one observation never predicts");
        check(feed(m,1025,72,140)==null,"two observations never swing");
        var f=feed(m,1050,74,155);
        check(f!=null && f.call==PitchForecastModel.Call.STRIKE,"central strike forecast");
        check(Math.abs(f.crossingMs-1115)<=1 && Math.abs(f.crossingX-79.2)<.5,"linear crossing");
        check(SwingDeadline.decide(f,1055,30)==SwingDeadline.Action.WAIT,"schedule before deadline");
        check(SwingDeadline.canBridgeMissing(f,1060,30,false),"brief miss preserves reservation");
        check(SwingDeadline.canBridgeMissing(f,1085,30,false),"due strike can dispatch across brief miss");
        check(!SwingDeadline.canBridgeMissing(f,1060,30,true),"scene changes cancel reservation");
        check(!SwingDeadline.canBridgeMissing(f,1141,30,false),"stale or passed crossing cannot bridge");
        check(!SwingDeadline.canBridgeMissing(null,1060,30,false),"no forecast cannot bridge");
        check(SwingDeadline.decide(f,1085,30)==SwingDeadline.Action.FIRE,"fire on deadline");
        check(SwingDeadline.decide(f,1100,30)==SwingDeadline.Action.FIRE,"bounded late fallback");
        check(SwingDeadline.decide(f,1110,30)==SwingDeadline.Action.EXPIRED,"late beyond window");
        check(SwingDeadline.decide(f,1120,30)==SwingDeadline.Action.EXPIRED,"never after crossing");
        check(SwingDeadline.decide(f,1120,0)==SwingDeadline.Action.EXPIRED,"stale");
        long pitch=f.pitchId;
        f=feed(m,1075,76,170);
        check(f!=null && f.pitchId==pitch,"same pitch");
        f=feed(m,1116,81,195);
        check(f!=null && f.crossed && SwingDeadline.decide(f,1116,0)==SwingDeadline.Action.EXPIRED,"observed crossing display only");
        m.missing(1800);feed(m,1800,70,125);feed(m,1825,72,140);f=feed(m,1850,74,155);
        check(f!=null && f.pitchId>pitch,"new pitch id");
        m.reset();
        feed(m,2000,127,120);feed(m,2025,130,135);f=feed(m,2050,133,150);
        check(f!=null && f.call==PitchForecastModel.Call.BALL,"outside right");
        check(SwingDeadline.decide(f,2055,70)==SwingDeadline.Action.NO_STRIKE,"do not swing at ball");
        m.reset();
        feed(m,3000,15,120);feed(m,3025,13,135);f=feed(m,3050,11,150);
        check(f!=null && f.call==PitchForecastModel.Call.BALL,"outside left");
        m.reset();
        feed(m,4000,120,120);feed(m,4025,121,135);f=feed(m,4050,122,150);
        check(f!=null && f.call==PitchForecastModel.Call.UNCERTAIN,"edge uncertainty");
        check(SwingDeadline.decide(f,4055,30)==SwingDeadline.Action.NO_STRIKE,"uncertain never fires");
        m.reset();
        // y=80+.25*t+.003*t^2; true crossing at about 160 ms.
        for(int t=0;t<=100;t+=20)f=feed(m,5000+t,74+.12*t,80+.25*t+.003*t*t);
        check(f!=null && f.accelerationY>0 && Math.abs(f.crossingMs-5158)<10,"accelerating pitch crossing");
        m.reset();
        feed(m,6000,70,100);feed(m,6025,70,100);check(feed(m,6050,70,100)==null,"static bright object");
        m.reset();
        feed(m,7000,70,100);feed(m,7025,71,115);check(feed(m,7200,72,140)==null,"long gap clears fit");
        m.reset();
        feed(m,8000,70,100);feed(m,8025,71,120);check(feed(m,8050,145,150)==null,"position jump clears fit");
        m.reset();
        feed(m,9000,70,100);feed(m,9025,72,120);check(feed(m,9050,74,95)==null,"direction reversal");
        check(m.observe(9080,Double.NaN,110,.9,L,R,Y)==null,"nonfinite measurement");
        check(m.observe(9090,75,Double.NaN,.9,L,R,Y)==null,"nonfinite height");
        // Lateral curvature is evaluated from observed coordinates only.
        m.reset();
        for(int i=0;i<7;i++){
            double y=105+12*i,dy=y-105;
            f=m.observe(1000+22*i,65+.20*dy+.003*dy*dy,y,.9,L,R,Y);
        }
        double curvedTruth=65+.20*89+.003*89*89;
        check(f!=null && Math.abs(f.crossingX-curvedTruth)<3,"curved lateral trajectory");
        m.reset();
        for(int i=0;i<7;i++){
            double y=105+12*i,dy=y-105;
            f=m.observe(1000+22*i,65+.20*dy+(i==2?10:0),y,.9,L,R,Y);
        }
        check(f!=null && Math.abs(f.crossingX-(65+.20*89))<3,"single lateral outlier");
        m.reset();
        for(int i=0;i<7;i++){
            double y=105+12*i;
            f=m.observe(1000+22*i,122,y,.9,L,R,Y);
        }
        check(f!=null && f.call==PitchForecastModel.Call.UNCERTAIN,"boundary remains uncertain");
        // Filtered forecasts remain finite under uneven frame intervals and measurement noise.
        m.reset();
        int[] times={0,17,39,60,86,107,133};
        double[] noise={1,-1,2,-2,1,0,-1};
        for(int i=0;i<times.length;i++){
            double y=100+.60*times[i];
            f=m.observe(12000+times[i],70+.25*(y-100)+noise[i],y,.85,L,R,Y);
        }
        check(f!=null && Double.isFinite(f.crossingX) && Math.abs(f.crossingX-93.5)<5,
            "Kalman irregular noisy observations");
        check(f.call==PitchForecastModel.Call.STRIKE,"filtered central strike");
        m.missing(13000);
        check(feed(m,13001,75,110)==null,"filter cleared after gap");
        check(DetectionDisplay.forecastColor(PitchForecastModel.Call.BALL)==0xff00ff00,"green ball");
        check(DetectionDisplay.forecastColor(PitchForecastModel.Call.STRIKE)==0xffffff00,"yellow strike");
        check(DetectionDisplay.forecastColor(PitchForecastModel.Call.UNCERTAIN)==0xffffffff,"white unknown");
        // Identical path and pitch label, different measured speeds.
        long fastCross=0,slowCross=0;
        for(double speed:new double[]{.85,.48}){
            m.reset();
            for(int t:new int[]{0,17,39,60,80}){
                double y=100+speed*t;
                f=feed(m,15000+t,70+.12*(y-100),y);
            }
            check(f!=null,"speed-specific forecast");
            check(Math.abs(f.crossingMs-(15000+94/speed))<=2,"speed-specific arrival");
            if(speed>.7)fastCross=f.crossingMs;else slowCross=f.crossingMs;
        }
        check(slowCross-fastCross>70,"same path has different deadlines");
        m.reset();
        // A slowing projection must also be eligible for a curved time fit.
        for(int t=0;t<=100;t+=20){
            double y=90+.9*t-.0015*t*t;
            f=feed(m,16000+t,70+.10*(y-90),y);
        }
        double slowCrossTruth=(.9-Math.sqrt(.9*.9-4*.0015*104))/.003;
        check(f!=null && f.accelerationY<0 && Math.abs(f.crossingMs-(16000+slowCrossTruth))<5,
            "decelerating arrival");
        m.reset();
        feed(m,17000,70,100);feed(m,17020,71,112);feed(m,17040,72,124);
        check(feed(m,17060,73,155)==null,"displaced latest sample cannot trigger");
        System.out.println("PitchForecastModelTest PASS: linear, acceleration, balls, strikes, uncertainty, freshness, late guard, pitch identity");
    }
}

