package com.example.linetracker;

import java.io.*;

/** Small trained three-frame grayscale patch MLP. Inference uses measured
 * current/past pixels only. The score is a ranking signal, not a calibrated
 * probability of a game strike. */
public final class NeuralPatchModel {
    private final float[] w0=new float[243*32],b0=new float[32],
        w1=new float[32*16],b1=new float[16],w2=new float[16],b2=new float[1];
    private final float[] x=new float[243],h1=new float[32],h2=new float[16];
    public NeuralPatchModel(InputStream stream)throws IOException {
        try(var in=new DataInputStream(new BufferedInputStream(stream))){
            if(in.readInt()!=0x4e504c31||in.readInt()!=243||in.readInt()!=32||
                in.readInt()!=16||in.readInt()!=1)throw new IOException("Invalid patch model");
            for(float[] a:new float[][]{w0,b0,w1,b1,w2,b2})
                for(int i=0;i<a.length;i++){
                    a[i]=in.readFloat();if(!Float.isFinite(a[i])||Math.abs(a[i])>100)throw new IOException("Invalid weight");
                }
            if(in.read()!=-1)throw new IOException("Unexpected model data");
        }
    }
    public double predict(float[] current,float[] previous,float[] older,int w,int h,int cx,int cy){
        if(current==null||previous==null||older==null||w<=0||h<=0||current.length<w*h||
            previous.length<w*h||older.length<w*h||cx<0||cx>=w||cy<0||cy>=h)return Double.NaN;
        int k=0;float sum=0;
        for(int dy=-4;dy<=4;dy++)for(int dx=-4;dx<=4;dx++){
            int ix=Math.max(0,Math.min(w-1,cx+dx)),iy=Math.max(0,Math.min(h-1,cy+dy));
            float v=current[iy*w+ix];x[k++]=v;sum+=v;
        }
        float mean=sum/81;
        for(int channel=1;channel<3;channel++){
            float[] a=channel==1?previous:older;
            for(int dy=-4;dy<=4;dy++)for(int dx=-4;dx<=4;dx++){
                int ix=Math.max(0,Math.min(w-1,cx+dx)),iy=Math.max(0,Math.min(h-1,cy+dy));
                x[k++]=a[iy*w+ix];
            }
        }
        for(int i=0;i<243;i++)x[i]=Math.max(-3,Math.min(3,(x[i]-mean)/64));
        for(int j=0;j<32;j++){
            float z=b0[j];for(int i=0;i<243;i++)z+=x[i]*w0[i*32+j];h1[j]=Math.max(0,z);
        }
        for(int j=0;j<16;j++){
            float z=b1[j];for(int i=0;i<32;i++)z+=h1[i]*w1[i*16+j];h2[j]=Math.max(0,z);
        }
        float z=b2[0];for(int i=0;i<16;i++)z+=h2[i]*w2[i];
        return 1/(1+Math.exp(-Math.max(-30,Math.min(30,z))));
    }
    public BallTrackletSelector.Observation rescore(BallTrackletSelector.Observation p,
            float[] cur,float[] prev,float[] older,int w,int h){
        double score=predict(cur,prev,older,w,h,p.x,p.y);
        if(!Double.isFinite(score))return p;
        return new BallTrackletSelector.Observation(p.time,p.x,p.y,
            Math.min(1,p.score*(.65+.70*score)));
    }
}
