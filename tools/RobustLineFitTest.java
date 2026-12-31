package com.example.linetracker;

import java.util.Random;
public final class RobustLineFitTest {
    static void check(boolean v,String m){if(!v)throw new AssertionError(m);}
    public static void main(String[] args) {
        Random random=new Random(37);
        double robustError=0,plainError=0;
        for(int trial=0;trial<500;trial++) {
            int n=7; double[] t=new double[n],y=new double[n],w=new double[n];
            for(int i=0;i<n;i++){
                t[i]=(i-6)*.2;
                y[i]=120+55*t[i]+random.nextGaussian()*.8;
                w[i]=1;
            }
            int bad=random.nextInt(n);y[bad]+=(random.nextBoolean()?1:-1)*(18+random.nextDouble()*18);
            double[] fit=RobustLineFit.fit(t,y,w);
            check(fit!=null,"fit");
            double mt=0,my=0,tt=0,ty=0;
            for(int i=0;i<n;i++){mt+=t[i]/n;my+=y[i]/n;}
            for(int i=0;i<n;i++){tt+=(t[i]-mt)*(t[i]-mt);ty+=(t[i]-mt)*(y[i]-my);}
            double slope=ty/tt,intercept=my-slope*mt;
            double truth=120+55*.7;
            robustError+=Math.abs(fit[0]+fit[1]*.7-truth);
            plainError+=Math.abs(intercept+slope*.7-truth);
        }
        check(robustError<plainError,"outlier resistance");
        check(RobustLineFit.fit(new double[]{1,1},new double[]{2,3},new double[]{1,1})==null,"degenerate");
        System.out.printf(java.util.Locale.ROOT,"RobustLineFitTest PASS: synthetic extrapolation MAE robust=%.2f ordinary=%.2f grid units, n=500%n",robustError/500,plainError/500);
    }
}
