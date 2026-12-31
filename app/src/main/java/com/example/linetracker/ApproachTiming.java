package com.example.linetracker;

/** Short-horizon kinematics in screen coordinates; no assumed real-world pitch speed. */
public final class ApproachTiming {
    private ApproachTiming(){}
    public static double acceleratedEta(long t0,double y0,long t1,double y1,long t2,double y2,double target) {
        double dt1=t1-t0,dt2=t2-t1;
        if(dt1<8||dt2<8||dt1>90||dt2>90||target<=y2)return Double.NaN;
        double v1=(y1-y0)/dt1,v2=(y2-y1)/dt2;
        if(v1<.06||v2<.12||v2>3.5||v2<1.28*v1)return Double.NaN;
        double a=2*(v2-v1)/(dt1+dt2);
        if(a<.001||a>.035)return Double.NaN;
        double v=v2+a*dt2*.5,dist=target-y2;
        double eta=2*dist/(v+Math.sqrt(v*v+2*a*dist));
        return Double.isFinite(eta)&&eta>=5&&eta<=180?eta:Double.NaN;
    }
    public static double blend(double baseline,double accelerated,boolean streakAligned) {
        if(!Double.isFinite(accelerated)||!Double.isFinite(baseline)||baseline<=0||
            accelerated>=baseline*.90||accelerated<baseline*.22)return baseline;
        // A large correction requires independent image evidence. Otherwise
        // conservatively retain most of the robust trajectory estimate.
        double gain=streakAligned?.70:.35;
        return baseline+gain*(accelerated-baseline);
    }
}
