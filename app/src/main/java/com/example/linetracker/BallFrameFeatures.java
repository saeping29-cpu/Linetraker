package com.example.linetracker;

import java.util.Arrays;

/** Pixel descriptor shared with tools/train_frame_model.py. All positions are observed. */
final class BallFrameFeatures {
    static final int W=152,H=275,N=427;
    private final float[] raw=new float[81], ordered=new float[81];
    private final int[] patch=new int[81];
    // All descriptor offsets are within 21 pixels. Tables avoid repeated
    // boundary checks and the 9x9 patch indices are reused for both past frames.
    private static final int[][] X=new int[W][43], Y=new int[H][43];
    static {
        for(int x=0;x<W;x++)for(int d=-21;d<=21;d++)X[x][d+21]=Math.max(0,Math.min(W-1,x+d));
        for(int y=0;y<H;y++)for(int d=-21;d<=21;d++)Y[y][d+21]=W*Math.max(0,Math.min(H-1,y+d));
    }
    // Three-way selection handles flat patches with many equal pixel values.
    private static float median81(float[] a) {
        int lo=0,hi=80;
        while(lo<hi) {
            float pivot=a[(lo+hi)>>>1];
            int lt=lo,i=lo,gt=hi;
            while(i<=gt) {
                float v=a[i];
                if(v<pivot){a[i]=a[lt];a[lt]=v;i++;lt++;}
                else if(v>pivot){a[i]=a[gt];a[gt]=v;gt--;}
                else i++;
            }
            if(40<lt)hi=lt-1;
            else if(40>gt)lo=gt+1;
            else return pivot;
        }
        return a[lo];
    }
    void fill(float[] f,float[] gray,byte[] hsv,float[] previous,float[] previous2,
              float[] dog,float[] motion,int x,int y) {
        int j=0;
        int[] xx=X[x], yy=Y[y];
        double sum=0;
        for(int dy=13;dy<=29;dy+=2) for(int dx=13;dx<=29;dx+=2) {
            int at=xx[dx]+yy[dy];
            float v=gray[at]/255f;
            patch[j]=at;raw[j]=v;ordered[j]=v;j++;sum+=v;
        }
        float median=median81(ordered);
        double mean=sum/81,variance=0;
        for(float v:raw) variance+=(v-mean)*(v-mean);
        double sd=Math.max(Math.sqrt(variance/81),.03);
        for(int i=0;i<81;i++) {f[i]=(float)((raw[i]-median)/sd);f[81+i]=raw[i];}
        j=162;
        for(int dy=19;dy<=23;dy++)for(int dx=19;dx<=23;dx++)f[j++]=gray[xx[dx]+yy[dy]]/255f;
        for(int dy=17;dy<=25;dy+=2)for(int dx=17;dx<=25;dx+=2)
            f[j++]=(hsv[3*(xx[dx]+yy[dy])+1]&255)/255f;
        for(int dy=0;dy<=42;dy+=7)for(int dx=0;dx<=42;dx+=7)f[j++]=gray[xx[dx]+yy[dy]]/255f;
        for(int k=0;k<2;k++) {
            float[] past=k==0?previous:previous2;
            for(int i=0;i<81;i++)f[j++]=past==null?0f:(gray[patch[i]]-past[patch[i]])/255f;
        }
        int at=xx[21]+yy[21];
        f[j++]=dog[at]/255f; f[j++]=motion[at]/255f;
        f[j++]=x/(float)W; f[j]=y/(float)H;
    }
}
