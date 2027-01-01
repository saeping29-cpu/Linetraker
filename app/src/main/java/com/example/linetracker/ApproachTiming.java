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
    /** Perspective model: apparent diameter rises approximately as inverse depth.
     * Fit y against diameter and inverse diameter against time. Only use a
     * consistent, growing track with recent image support and bounded extrapolation. */
    public static double sizeEta(long[] t,double[] y,BallStreak.Shape[] shapes,double target) {
        int n=t.length;
        if(n<3||y.length!=n||shapes.length!=n||target<=y[n-1])return Double.NaN;
        if(shapes[n-1]==null||!shapes[n-1].usableDiameter())return Double.NaN;
        // A short failed shape extraction must not discard all useful
        // preceding evidence. Keep the newest valid samples, never invent width.
        int[] index=new int[Math.min(n,6)];
        int k=0;
        for(int i=n-1;i>=0&&k<index.length;i--){
            if(t[n-1]-t[i]>210)break;
            if(shapes[i]==null||!shapes[i].usableDiameter())continue;
            if(k>0 && (t[index[k-1]]-t[i]<8 || t[index[k-1]]-t[i]>125))break;
            index[k++]=i;
        }
        if(k<3||t[n-1]-t[index[k-1]]<45)return Double.NaN;
        double[] d=new double[k],h=new double[k],u=new double[k],inv=new double[k];
        for(int j=0;j<k;j++){
            int i=index[k-1-j];
            BallStreak.Shape sh=shapes[i];
            d[j]=sh.diameter;h[j]=y[i];u[j]=t[i]-t[n-1];inv[j]=1/d[j];
            if(j>0 && (d[j]<d[j-1]*.85||h[j]<=h[j-1]))return Double.NaN;
        }
        double growth=d[k-1]-d[0],travel=h[k-1]-h[0];
        if(growth<1.5||d[k-1]<d[0]*1.23||travel<10)return Double.NaN;
        double[] a=line(d,h,k),b=line(u,inv,k);
        if(a==null||b==null||a[1]<=0||b[1]>=0)return Double.NaN;
        double targetD=(target-a[0])/a[1];
        if(targetD<=d[k-1]||targetD>d[k-1]+1.5*growth)return Double.NaN;
        // Require consistency with the last sample held out as a validation point.
        double[] ap=line(d,h,k-1),bp=line(u,inv,k-1);
        if(ap==null||bp==null||ap[1]<=0||bp[1]>=0||
           Math.abs(ap[0]+ap[1]*d[k-1]-h[k-1])>Math.max(3,travel*.15)||
           Math.abs(bp[0]-inv[k-1])>Math.max(.006,Math.abs(b[1]*u[0])*.22))return Double.NaN;
        for(int j=0;j<k;j++){
            if(Math.abs(a[0]+a[1]*d[j]-h[j])>Math.max(3,travel*.15)||
               Math.abs(b[0]+b[1]*u[j]-inv[j])>Math.max(.006,Math.abs(b[1]*u[0])*.22))return Double.NaN;
        }
        double eta=(1/targetD-inv[k-1])/b[1];
        return Double.isFinite(eta)&&eta>=5&&eta<=180?eta:Double.NaN;
    }
    private static double[] line(double[] x,double[] y,int n){
        double mx=0,my=0,xx=0,xy=0;
        for(int i=0;i<n;i++){mx+=x[i];my+=y[i];}
        mx/=n;my/=n;
        for(int i=0;i<n;i++){xx+=(x[i]-mx)*(x[i]-mx);xy+=(x[i]-mx)*(y[i]-my);}
        if(xx<1e-9)return null;
        double slope=xy/xx;
        return new double[]{my-slope*mx,slope};
    }
    public static double fuseSize(double baseline,double size){
        if(!Double.isFinite(size)||!Double.isFinite(baseline)||baseline<=0||
           size<baseline*.55||size>baseline*1.45)return baseline;
        return baseline+.35*(size-baseline);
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
