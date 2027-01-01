package com.example.linetracker;

/** Causal, hand-designed motion attention. A lightweight experiment inspired
 * by motion-aware tracking; no pretrained TrackNet weights are included. */
public final class TemporalMotionAttention {
    private static double clamp(double x){return Math.max(0,Math.min(1,x));}
    private static double contrast(float[] a,int w,int x,int y){
        int i=y*w+x;
        return Math.max(0,a[i]-(a[i-2]+a[i+2]+a[i-2*w]+a[i+2*w])*.25);
    }
    /** Dense score for candidate proposal, using only current and past frames.
     * The preceding motion may be displaced towards the release point. */
    public void map(float[] current,float[] previous,float[] older,float[] dog,
                    int w,int h,float[] out){
        java.util.Arrays.fill(out,0);
        if(previous==null||older==null||current.length<w*h||out.length<w*h)return;
        for(int y=4;y<h-2;y++)for(int x=3;x<w-3;x++){
            int i=y*w+x;
            double rise=Math.max(0,current[i]-previous[i]);
            double blob=Math.max(0,Math.min(1,dog[i]/5.0));
            if(rise<3||blob==0)continue;
            // A previous bright point slightly above the current one supports
            // the incoming path. Keep the single-frame response as a fallback.
            double prior=0;
            for(int dy=1;dy<=Math.min(10,y-2);dy+=3)
                for(int dx=-2;dx<=2;dx+=2){
                    int xx=x+dx,yy=y-dy;
                    if(xx<2||xx>=w-2||yy<2)continue;
                    double c=contrast(previous,w,xx,yy);
                    double r=Math.max(0,previous[yy*w+xx]-older[yy*w+xx]);
                    prior=Math.max(prior,Math.min(c,r));
                }
            out[i]=(float)(blob*clamp(rise/30)*(.35+.65*clamp(prior/24)));
        }
    }
    public double support(float[] map,int w,int x,int y){
        if(x<0||y<0||x>=w||y*w+x>=map.length)return 0;
        return clamp(map[y*w+x]);
    }
}
