package com.example.linetracker;

import java.util.Arrays;

/** Display-only radial edge estimate on a native-resolution luminance patch. */
final class NativeBallRadius {
    private final double[] edges=new double[16];
    // Returns NaN when the local image does not support a circular boundary.
    double estimate(byte[] rgba,int width,int height,double cx,double cy,double hint) {
        if(width<5||height<5||rgba.length<(long)width*height*4||!Double.isFinite(hint))return Double.NaN;
        int limit=(int)Math.min(32,Math.max(3,Math.ceil(hint*1.5)));
        if(cx<limit+1||cy<limit+1||cx>=width-limit-1||cy>=height-limit-1)return Double.NaN;
        int n=0;
        for(int k=0;k<16;k++){
            double a=2*Math.PI*k/16,dx=Math.cos(a),dy=Math.sin(a);
            double best=0,where=0;
            for(int r=2;r<=limit;r++){
                double inner=sample(rgba,width,cx+dx*(r-1),cy+dy*(r-1));
                double outer=sample(rgba,width,cx+dx*(r+1),cy+dy*(r+1));
                double drop=inner-outer;
                // Mild prior limits attraction to distant background edges.
                double q=drop/(1+.25*Math.abs(r-hint)/Math.max(2,hint));
                if(q>best){best=q;where=r;}
            }
            if(best>=18)edges[n++]=where;
        }
        if(n<9)return Double.NaN;
        Arrays.sort(edges,0,n);
        double med=(edges[(n-1)/2]+edges[n/2])*.5;
        int close=0;
        for(int i=0;i<n;i++)if(Math.abs(edges[i]-med)<=Math.max(1.5,med*.25))close++;
        return close>=9 ? med : Double.NaN;
    }
    private static double sample(byte[] p,int w,double x,double y){
        int ix=(int)x,iy=(int)y;double fx=x-ix,fy=y-iy;
        return (1-fy)*((1-fx)*gray(p,w,ix,iy)+fx*gray(p,w,ix+1,iy))+
            fy*((1-fx)*gray(p,w,ix,iy+1)+fx*gray(p,w,ix+1,iy+1));
    }
    private static double gray(byte[] p,int w,int x,int y){
        int i=4*(y*w+x);
        return .299*(p[i]&255)+.587*(p[i+1]&255)+.114*(p[i+2]&255);
    }
}
