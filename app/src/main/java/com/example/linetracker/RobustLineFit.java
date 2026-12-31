package com.example.linetracker;

import java.util.Arrays;

/** Median pair-slope initialization for a Huber-weighted line fit. */
final class RobustLineFit {
    private RobustLineFit() {}
    static double median(double[] a, int n) {
        double[] b=Arrays.copyOf(a,n); Arrays.sort(b);
        return n%2==0 ? (b[n/2-1]+b[n/2])*.5 : b[n/2];
    }
    static double[] fit(double[] t,double[] y,double[] base) {
        int n=t.length;
        if(n<2 || y.length!=n || base.length!=n) return null;
        double[] slopes=new double[n*(n-1)/2],tmp=new double[n],w=new double[n];
        int k=0;
        for(int i=0;i<n;i++) for(int j=i+1;j<n;j++) {
            double dt=t[j]-t[i];
            if(Math.abs(dt)>1e-6) slopes[k++]=(y[j]-y[i])/dt;
        }
        if(k==0)return null;
        double slope=median(slopes,k);
        for(int i=0;i<n;i++)tmp[i]=y[i]-slope*t[i];
        double intercept=median(tmp,n);
        for(int iteration=0;iteration<4;iteration++) {
            for(int i=0;i<n;i++)tmp[i]=y[i]-intercept-slope*t[i];
            double center=median(tmp,n);
            for(int i=0;i<n;i++)tmp[i]=Math.abs(tmp[i]-center);
            double scale=Math.max(1.5,1.4826*median(tmp,n));
            double sw=0,mt=0,my=0;
            for(int i=0;i<n;i++) {
                double residual=Math.abs(y[i]-intercept-slope*t[i]);
                w[i]=base[i]*Math.min(1,1.5*scale/Math.max(1e-6,residual));
                sw+=w[i];mt+=w[i]*t[i];my+=w[i]*y[i];
            }
            if(sw<=0)return null;
            mt/=sw;my/=sw;
            double tt=0,ty=0;
            for(int i=0;i<n;i++){tt+=w[i]*(t[i]-mt)*(t[i]-mt);ty+=w[i]*(t[i]-mt)*(y[i]-my);}
            if(tt<1e-8)return null;
            slope=ty/tt;intercept=my-slope*mt;
        }
        return Double.isFinite(slope)&&Double.isFinite(intercept) ? new double[]{intercept,slope} : null;
    }
}
