package com.example.linetracker;

import android.content.Context;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

/** Experimental landscape detector. Coordinates are measured on the current frame. */
public final class ForestBallDetector {
    private static final int W = 960, H = 540, X0 = 360, Y0 = 145, X1 = 610, Y1 = 445;
    private final BallForest model;
    private Mat previous1, previous2;
    private long time1, time2;
    private int count;
    public static final class Detection {
        public final float x, y;
        public final double score;
        Detection(float x, float y, double score) { this.x=x; this.y=y; this.score=score; }
    }
    private static final class Candidate {
        final int x, y;
        final float score;
        Candidate(int x, int y, float score) { this.x=x; this.y=y; this.score=score; }
    }
    public ForestBallDetector(Context context) throws IOException {
        model = new BallForest(context.getAssets().open("ball_forest_landscape.bin"));
    }
    public int candidateCount() { return count; }
    private static Mat temp(ArrayList<Mat> pool) {
        Mat m = new Mat(); pool.add(m); return m;
    }
    private static Mat crop(Mat image, float x, float y, ArrayList<Mat> pool) {
        Mat patch=temp(pool), gray=temp(pool), resized=temp(pool), result=temp(pool);
        Imgproc.getRectSubPix(image, new Size(17,17), new Point(x,y), patch);
        Imgproc.cvtColor(patch, gray, Imgproc.COLOR_BGR2GRAY);
        Imgproc.resize(gray, resized, new Size(31,31), 0, 0, Imgproc.INTER_LINEAR);
        resized.convertTo(result, CvType.CV_32F, 1.0/255.0);
        return result;
    }
    private static float[] values(Mat m, int n) {
        float[] v=new float[n]; m.get(0,0,v); return v;
    }
    private static double mean(float[] v) {
        double sum=0; for(float a:v) sum+=a; return sum/v.length;
    }
    private static double std(float[] v, double mean) {
        double sum=0; for(float a:v) sum+=(a-mean)*(a-mean);
        return Math.sqrt(sum/v.length);
    }
    private float[] features(Mat image, int x, int y, long now) {
        ArrayList<Mat> pool=new ArrayList<>();
        try {
            Mat a=crop(image,x,y,pool), small=temp(pool);
            Imgproc.resize(a,small,new Size(9,9),0,0,Imgproc.INTER_AREA);
            float[] s=values(small,81), sorted=s.clone();
            Arrays.sort(sorted);
            double center=sorted[40], sd=Math.max(std(s,mean(s)),.03);
            float[] f=new float[202]; int j=0;
            for(float v:s) f[j++]=(float)((v-center)/sd);
            Mat gx=temp(pool), gy=temp(pool), mag=temp(pool), grad=temp(pool);
            Imgproc.Sobel(a,gx,CvType.CV_32F,1,0);
            Imgproc.Sobel(a,gy,CvType.CV_32F,0,1);
            Core.magnitude(gx,gy,mag);
            Imgproc.resize(mag,grad,new Size(4,4),0,0,Imgproc.INTER_AREA);
            for(float v:values(grad,16)) f[j++]=v;
            float[] av=values(a,31*31);
            double am=mean(av), middle=0, max=0;
            for(int row=0;row<31;row++) for(int col=0;col<31;col++) {
                float v=av[row*31+col]; max=Math.max(max,v);
                if(row>=12 && row<19 && col>=12 && col<19) middle+=v;
            }
            Mat patch=temp(pool), hsv=temp(pool);
            Imgproc.getRectSubPix(image,new Size(9,9),new Point(x,y),patch);
            Imgproc.cvtColor(patch,hsv,Imgproc.COLOR_BGR2HSV);
            f[j++]=(float)am; f[j++]=(float)std(av,am);
            f[j++]=(float)(middle/49); f[j++]=(float)max;
            f[j++]=(float)(Core.mean(hsv).val[1]/255.0);
            Mat[] history={previous1,previous2}; long[] times={time1,time2};
            for(int k=0;k<2;k++) {
                if(history[k]==null || now-times[k]<=0 || now-times[k]>500) { j+=50; continue; }
                Mat old=crop(history[k],x,y,pool), delta=temp(pool), tiny=temp(pool), absolute=temp(pool);
                Core.subtract(a,old,delta);
                Imgproc.resize(delta,tiny,new Size(7,7),0,0,Imgproc.INTER_AREA);
                for(float v:values(tiny,49)) f[j++]=v;
                Core.absdiff(a,old,absolute);
                f[j++]=(float)Core.mean(absolute).val[0];
            }
            return f;
        } finally { for(Mat m:pool) m.release(); }
    }
    private ArrayList<Candidate> candidates(Mat image) {
        ArrayList<Mat> pool=new ArrayList<>();
        try {
            Mat region=new Mat(image,new Rect(X0,Y0,X1-X0,Y1-Y0)); pool.add(region);
            Mat gray=temp(pool), fl=temp(pool), base=temp(pool), score=temp(pool);
            Imgproc.cvtColor(region,gray,Imgproc.COLOR_BGR2GRAY);
            gray.convertTo(fl,CvType.CV_32F);
            Imgproc.GaussianBlur(fl,base,new Size(0,0),.8);
            boolean first=true;
            for(double sigma:new double[]{1.5,4,8}) {
                Mat blur=temp(pool), diff=temp(pool);
                Imgproc.GaussianBlur(base,blur,new Size(0,0),sigma);
                Core.subtract(base,blur,diff);
                if(first) { diff.copyTo(score); first=false; }
                else Core.max(score,diff,score);
            }
            Mat dilated=temp(pool), kernel=Mat.ones(5,5,CvType.CV_8U); pool.add(kernel);
            Imgproc.dilate(score,dilated,kernel);
            int n=(X1-X0)*(Y1-Y0), width=X1-X0;
            float[] a=values(score,n), b=values(dilated,n);
            ArrayList<Candidate> all=new ArrayList<>(), out=new ArrayList<>();
            for(int i=0;i<n;i++) if(a[i]>3 && a[i]==b[i])
                all.add(new Candidate(X0+i%width,Y0+i/width,a[i]));
            all.sort(Comparator.comparingDouble((Candidate c)->c.score).reversed()
                .thenComparing(Comparator.comparingInt((Candidate c)->c.y).reversed())
                .thenComparing(Comparator.comparingInt((Candidate c)->c.x).reversed()));
            for(Candidate c:all) {
                boolean near=false;
                for(Candidate p:out) if((c.x-p.x)*(c.x-p.x)+(c.y-p.y)*(c.y-p.y)<16) { near=true; break; }
                if(!near) out.add(c);
                if(out.size()>=75) break;
            }
            return out;
        } finally { for(Mat m:pool) m.release(); }
    }
    public Detection detect(Mat rgba, int screenW, int screenH, long now,
                            float left, float top, float right, float bottom) {
        if(screenW<=0 || screenH<=0 || rgba.cols()<screenW || rgba.rows()<screenH) return null;
        ArrayList<Mat> pool=new ArrayList<>();
        Mat image=temp(pool);
        try {
            Mat screen=new Mat(rgba,new Rect(0,0,screenW,screenH)); pool.add(screen);
            Mat resized=temp(pool);
            Imgproc.resize(screen,resized,new Size(W,H),0,0,Imgproc.INTER_LINEAR);
            Imgproc.cvtColor(resized,image,Imgproc.COLOR_RGBA2BGR);
            ArrayList<Candidate> cs=candidates(image);
            count=cs.size();
            Candidate best=null; double bestScore=-1;
            for(Candidate c:cs) {
                float x=c.x/(float)W, y=c.y/(float)H;
                if(x<left || x>right || y<top || y>bottom) continue;
                double p=model.predict(features(image,c.x,c.y,now));
                if(p>bestScore) { bestScore=p; best=c; }
            }
            return best!=null && bestScore>=.6 ?
                new Detection(best.x*(float)screenW/W,best.y*(float)screenH/H,bestScore) : null;
        } finally {
            if(!image.empty()) {
                if(previous2!=null) previous2.release();
                previous2=previous1; time2=time1;
                previous1=image.clone(); time1=now;
            }
            for(Mat m:pool) m.release();
        }
    }
    public void reset() {
        if(previous1!=null) previous1.release();
        if(previous2!=null) previous2.release();
        previous1=null; previous2=null; time1=0; time2=0; count=0;
    }
}
