package com.example.linetracker;

import java.util.Random;

/** Golden descriptor hash from the v6 implementation, including image borders and missing history. */
public final class FeatureParityTest {
    static long fingerprint() {
        int n=BallFrameFeatures.W*BallFrameFeatures.H;
        float[] gray=new float[n],p1=new float[n],p2=new float[n],dog=new float[n],motion=new float[n];
        byte[] hsv=new byte[3*n];Random random=new Random(81219);random.nextBytes(hsv);
        for(int i=0;i<n;i++) {
            gray[i]=random.nextInt(256);p1[i]=random.nextInt(256);p2[i]=random.nextInt(256);
            dog[i]=random.nextFloat()*60;motion[i]=random.nextFloat()*30;
        }
        BallFrameFeatures f=new BallFrameFeatures();float[] out=new float[427];
        long hash=1;
        for(int i=0;i<1000;i++) {
            int x=i<4?(i%2==0?0:151):random.nextInt(152);
            int y=i<4?(i<2?0:274):random.nextInt(275);
            f.fill(out,gray,hsv,i%3==0?null:p1,i%4==0?null:p2,dog,motion,x,y);
            for(float value:out)hash=31*hash+Float.floatToIntBits(value);
        }
        return hash;
    }
    public static void main(String[] args) {
        long result=fingerprint();
        if(result!=EXPECTED)throw new AssertionError("Descriptor changed: "+result);
        System.out.println("Descriptor parity passed");
    }
    private static final long EXPECTED=204652250181971386L;
}
