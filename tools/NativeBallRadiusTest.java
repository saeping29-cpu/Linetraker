package com.example.linetracker;
public final class NativeBallRadiusTest {
    public static void main(String[] args) {
        int w=81;byte[] image=new byte[w*w*4];
        for(int y=0;y<w;y++)for(int x=0;x<w;x++){
            int i=4*(y*w+x),v=Math.hypot(x-40,y-40)<=7?235:55;
            image[i]=image[i+1]=image[i+2]=(byte)v;image[i+3]=(byte)255;
        }
        NativeBallRadius r=new NativeBallRadius();
        double a=r.estimate(image,w,w,40,40,8);
        if(!Double.isFinite(a)||Math.abs(a-7)>2)throw new AssertionError("radius "+a);
        java.util.Arrays.fill(image,(byte)90);
        if(Double.isFinite(r.estimate(image,w,w,40,40,8)))throw new AssertionError("flat");
        if(Double.isFinite(r.estimate(image,w,w,0,0,8)))throw new AssertionError("border");
        System.out.println("NativeBallRadiusTest PASS");
    }
}
