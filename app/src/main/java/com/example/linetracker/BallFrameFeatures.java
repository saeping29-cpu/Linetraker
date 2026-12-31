package com.example.linetracker;

import java.util.Arrays;

/** Pixel descriptor shared with tools/train_frame_model.py. All positions are observed. */
final class BallFrameFeatures {
    static final int W=152,H=275,N=427;
    private final float[] raw=new float[81], ordered=new float[81];
    private static int idx(int x,int y) {
        return Math.max(0,Math.min(W-1,x))+W*Math.max(0,Math.min(H-1,y));
    }
    void fill(float[] f,float[] gray,byte[] hsv,float[] previous,float[] previous2,
              float[] dog,float[] motion,int x,int y) {
        int j=0;
        double sum=0;
        for(int dy=-4;dy<=4;dy++) for(int dx=-4;dx<=4;dx++) {
            float v=gray[idx(x+dx*2,y+dy*2)]/255f;
            raw[j++]=v;sum+=v;
        }
        System.arraycopy(raw,0,ordered,0,81);
        Arrays.sort(ordered);
        double mean=sum/81,variance=0;
        for(float v:raw) variance+=(v-mean)*(v-mean);
        double sd=Math.max(Math.sqrt(variance/81),.03);
        for(int i=0;i<81;i++) {f[i]=(float)((raw[i]-ordered[40])/sd);f[81+i]=raw[i];}
        j=162;
        for(int dy=-2;dy<=2;dy++) for(int dx=-2;dx<=2;dx++) f[j++]=gray[idx(x+dx,y+dy)]/255f;
        for(int dy=-2;dy<=2;dy++) for(int dx=-2;dx<=2;dx++)
            f[j++]=(hsv[3*idx(x+dx*2,y+dy*2)+1]&255)/255f;
        for(int dy=-3;dy<=3;dy++) for(int dx=-3;dx<=3;dx++) f[j++]=gray[idx(x+dx*7,y+dy*7)]/255f;
        for(int k=0;k<2;k++) {
            float[] past=k==0?previous:previous2;
            for(int dy=-4;dy<=4;dy++) for(int dx=-4;dx<=4;dx++) {
                int at=idx(x+dx*2,y+dy*2);
                f[j++]=past==null?0f:(gray[at]-past[at])/255f;
            }
        }
        int at=idx(x,y);
        f[j++]=dog[at]/255f; f[j++]=motion[at]/255f;
        f[j++]=x/(float)W; f[j]=y/(float)H;
    }
}
