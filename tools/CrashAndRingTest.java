package com.example.linetracker;

import java.util.Arrays;
import java.util.Locale;
import java.util.MissingFormatWidthException;

public final class CrashAndRingTest {
    private static void check(boolean ok,String msg) { if(!ok) throw new AssertionError(msg); }
    private static float[] disk(int w,int h,int x,int y,int r) {
        float[] a=new float[w*h];Arrays.fill(a,50);
        for(int j=0;j<h;j++)for(int i=0;i<w;i++)
            if((i-x)*(i-x)+(j-y)*(j-y)<=r*r)a[j*w+i]=230;
        return a;
    }
    public static void main(String[] args) {
        boolean reproduced=false;
        try { String.format(Locale.US,"%0.1f",4.5f); }
        catch(MissingFormatWidthException e){reproduced=true;}
        check(reproduced,"old UI crash reproduced");
        Locale old=Locale.getDefault();
        try { Locale.setDefault(Locale.GERMANY);
            check("4.5".equals(DetectionDisplay.radiusText(4.5f)),"radius format regression");
        } finally { Locale.setDefault(old); }
        check(DetectionDisplay.color(false)==0xff00ff00,"ball green");
        check(DetectionDisplay.color(true)==0xffffff00,"strike yellow");
        check(FrameInputLayout.fits(3,2,4,16,28),"valid final row without padding");
        check(!FrameInputLayout.fits(3,2,4,16,27),"truncated buffer rejected");
        check(FrameInputLayout.fits(3,2,4,12,24),"packed buffer");
        check(!FrameInputLayout.fits(3,2,3,12,24),"unexpected pixel stride");
        check(!FrameInputLayout.fits(3,2,4,11,24),"invalid row stride");
        check(!FrameInputLayout.fits(Integer.MAX_VALUE,2,4,Integer.MAX_VALUE,Integer.MAX_VALUE),"overflow guard");
        BallRingRadius ring=new BallRingRadius();
        int w=152,h=275;
        for(int r:new int[]{2,3,6,10,15}) {
            float measured=ring.estimate(disk(w,h,70,150,r),w,h,70,150);
            check(measured>=r && measured<=r+2,"size "+r+": "+measured);
        }
        check(ring.estimate(disk(w,h,0,0,3),w,h,0,0)>=3,"clipped ball");
        float[] uniform=new float[w*h];Arrays.fill(uniform,230);
        check(ring.estimate(uniform,w,h,70,150)==4f,"uniform white fallback");
        check(ring.estimate(uniform,w,h,-1,150)==4f,"invalid center fallback");
        System.out.println("CrashAndRingTest PASS: formatting, colors, stride guards, radius and borders");
    }
}
