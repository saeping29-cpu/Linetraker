package com.example.linetracker;

import android.content.Context;
import android.os.Handler;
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
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

/** Landscape detector. All image operations are confined to the selected region. */
public final class ForestBallDetector {
    private static final int W = 960, H = 540;
    private static final int X0 = (W * DetectionRegion.LEFT + 99) / 100;
    private static final int Y0 = (H * DetectionRegion.TOP + 99) / 100;
    private static final int X1 = W * DetectionRegion.RIGHT / 100;
    private static final int Y1 = H * DetectionRegion.BOTTOM / 100;
    private static final int RW = X1 - X0, RH = Y1 - Y0;
    // Bounded inference cost. Selection uses the existing local-contrast score.
    private static final int MAX_CANDIDATES = 75;
    private static final int MIN_FULL_CANDIDATES = 12;
    private static final double GATE_THRESHOLD = 0.04;
    private static final Size PATCH = new Size(17,17), COLOR_PATCH = new Size(9,9);
    private static final Size FEATURE_SIZE = new Size(31,31), SMALL = new Size(9,9);
    private static final Size GRAD_SIZE = new Size(4,4), TEMP_SIZE = new Size(7,7);
    private static final Size AUTO_KERNEL = new Size(0,0);
    private static final double[] SIGMAS = {1.5, 4, 8};

    private final BallForest model, gate;
    // Reuse native allocations across candidates and frames on the vision thread.
    private final Mat scaled=new Mat(), image=new Mat(), gray=new Mat(), fl=new Mat();
    private final Mat base=new Mat(), blur=new Mat(), diff=new Mat(), score=new Mat(), dilated=new Mat();
    private final Mat kernel=Mat.ones(5,5,CvType.CV_8U);
    private final Mat patch=new Mat(), patchGray=new Mat(), resized=new Mat();
    private final Mat a=new Mat(), old=new Mat(), small=new Mat(), gx=new Mat(), gy=new Mat();
    private final Mat mag=new Mat(), grad=new Mat(), colorPatch=new Mat(), hsv=new Mat();
    private final Mat delta=new Mat(), tiny=new Mat(), absolute=new Mat();
    private final RegionFrameHistory history;
    private final BallTrackletSelector selector=new BallTrackletSelector();
    private final Mat sceneSmall=new Mat(), scenePrevious=new Mat(), sceneDelta=new Mat();
    private final Mat redLow=new Mat(), redHigh=new Mat(), redMask=new Mat();
    private final Size SCENE_SIZE=new Size(38,69);
    private boolean hasScenePrevious;
    private final Mat[] work = {scaled,image,gray,fl,base,blur,diff,score,dilated,kernel,
        patch,patchGray,resized,a,old,small,gx,gy,mag,grad,colorPatch,hsv,delta,tiny,absolute,
        sceneSmall,scenePrevious,sceneDelta,redLow,redHigh,redMask};
    private int count, lastWidth, lastHeight;
    private final float[] scoreValues=new float[RW*RH], peakValues=new float[RW*RH];
    private final float[] smallValues=new float[81], sorted=new float[81], gradValues=new float[16];
    private final float[] aValues=new float[31*31], tinyValues=new float[49];
    private final float[][] featureCache=new float[MAX_CANDIDATES][202];

    public static final class Detection {
        public final float x, y;
        public final double score;
        public final long[] observedTimes;
        public final float[] observedX, observedY;
        public final double[] observedScores;
        Detection(float x, float y, double score, java.util.List<BallTrackletSelector.Observation> points) {
            this.x=x; this.y=y; this.score=score;
            int n=points.size();
            observedTimes=new long[n]; observedX=new float[n]; observedY=new float[n]; observedScores=new double[n];
            for(int i=0;i<n;i++) {
                BallTrackletSelector.Observation p=points.get(i);
                observedTimes[i]=p.time; observedX[i]=p.x; observedY[i]=p.y; observedScores[i]=p.score;
            }
        }
    }
    private static final class Candidate {
        final int x, y;
        final float score;
        int index;
        double gateScore;
        boolean selected;
        Candidate(int x, int y, float score) { this.x=x; this.y=y; this.score=score; }
    }
    public ForestBallDetector(Context context, Handler handler) throws IOException {
        history = new RegionFrameHistory(handler);
        model = new BallForest(context.getAssets().open("ball_forest_landscape.bin"));
        gate = new BallForest(context.getAssets().open("ball_gate_landscape.bin"));
    }
    public int candidateCount() { return count; }

    private void crop(Mat source, int x, int y, Mat result) {
        Imgproc.getRectSubPix(source, PATCH, new Point(x,y), patch);
        Imgproc.cvtColor(patch, patchGray, Imgproc.COLOR_BGR2GRAY);
        Imgproc.resize(patchGray, resized, FEATURE_SIZE, 0, 0, Imgproc.INTER_LINEAR);
        resized.convertTo(result, CvType.CV_32F, 1.0/255.0);
    }
    private static double mean(float[] v) {
        double sum=0; for(float z:v) sum+=z; return sum/v.length;
    }
    private static double std(float[] v, double mean) {
        double sum=0; for(float z:v) sum+=(z-mean)*(z-mean);
        return Math.sqrt(sum/v.length);
    }
    // The cheap stage uses only the spatial descriptor and color statistics.
    private void cheapFeatures(int x, int y, float[] feature) {
        crop(image,x,y,a);
        Imgproc.resize(a,small,SMALL,0,0,Imgproc.INTER_AREA);
        small.get(0,0,smallValues);
        System.arraycopy(smallValues,0,sorted,0,81);
        Arrays.sort(sorted);
        double center=sorted[40], sd=Math.max(std(smallValues,mean(smallValues)),.03);
        for(int i=0;i<81;i++) feature[i]=(float)((smallValues[i]-center)/sd);
        a.get(0,0,aValues);
        double am=mean(aValues), middle=0, max=0;
        for(int row=0;row<31;row++) for(int col=0;col<31;col++) {
            float v=aValues[row*31+col]; max=Math.max(max,v);
            if(row>=12 && row<19 && col>=12 && col<19) middle+=v;
        }
        Imgproc.getRectSubPix(image,COLOR_PATCH,new Point(x,y),colorPatch);
        Imgproc.cvtColor(colorPatch,hsv,Imgproc.COLOR_BGR2HSV);
        feature[97]=(float)am; feature[98]=(float)std(aValues,am);
        feature[99]=(float)(middle/49); feature[100]=(float)max;
        feature[101]=(float)(Core.mean(hsv).val[1]/255.0);
    }
    private void fullFeatures(int x, int y, long now, float[] feature) {
        crop(image,x,y,a);
        Imgproc.Sobel(a,gx,CvType.CV_32F,1,0);
        Imgproc.Sobel(a,gy,CvType.CV_32F,0,1);
        Core.magnitude(gx,gy,mag);
        Imgproc.resize(mag,grad,GRAD_SIZE,0,0,Imgproc.INTER_AREA);
        grad.get(0,0,gradValues);
        System.arraycopy(gradValues,0,feature,81,16);
        int j=temporal(history.recent(0),history.timestamp(0),x,y,now,feature,102);
        temporal(history.recent(1),history.timestamp(1),x,y,now,feature,j);
    }
    private int temporal(Mat history, long time, int x, int y, long now, float[] feature, int j) {
        if(history==null || time==0 || now-time<=0 || now-time>500 || history.empty()) {
            Arrays.fill(feature,j,j+50,0f);
            return j+50;
        }
        crop(history,x,y,old);
        Core.subtract(a,old,delta);
        Imgproc.resize(delta,tiny,TEMP_SIZE,0,0,Imgproc.INTER_AREA);
        tiny.get(0,0,tinyValues);
        for(float v:tinyValues) feature[j++]=v;
        Core.absdiff(a,old,absolute);
        feature[j++]=(float)Core.mean(absolute).val[0];
        return j;
    }
    private ArrayList<Candidate> candidates() {
        Imgproc.cvtColor(image,gray,Imgproc.COLOR_BGR2GRAY);
        gray.convertTo(fl,CvType.CV_32F);
        Imgproc.GaussianBlur(fl,base,AUTO_KERNEL,.8);
        boolean first=true;
        for(double sigma:SIGMAS) {
            Imgproc.GaussianBlur(base,blur,AUTO_KERNEL,sigma);
            Core.subtract(base,blur,diff);
            if(first) { diff.copyTo(score); first=false; }
            else Core.max(score,diff,score);
        }
        Imgproc.dilate(score,dilated,kernel);
        score.get(0,0,scoreValues); dilated.get(0,0,peakValues);
        ArrayList<Candidate> peaks=new ArrayList<>(), selected=new ArrayList<>();
        for(int i=0;i<scoreValues.length;i++) {
            if(scoreValues[i]>3 && scoreValues[i]==peakValues[i])
                peaks.add(new Candidate(i%RW,i/RW,scoreValues[i]));
        }
        peaks.sort(Comparator.comparingDouble((Candidate c)->c.score).reversed()
            .thenComparing(Comparator.comparingInt((Candidate c)->c.y).reversed())
            .thenComparing(Comparator.comparingInt((Candidate c)->c.x).reversed()));
        for(Candidate c:peaks) {
            boolean near=false;
            for(Candidate p:selected)
                if((c.x-p.x)*(c.x-p.x)+(c.y-p.y)*(c.y-p.y)<16) { near=true; break; }
            if(!near) selected.add(c);
            if(selected.size()>=MAX_CANDIDATES) break;
        }
        return selected;
    }
    /** Broad red announcement bars can resemble a moving ball. */
    private boolean announcementBanner() {
        Imgproc.cvtColor(image,hsv,Imgproc.COLOR_BGR2HSV);
        Core.inRange(hsv,new Scalar(0,95,55),new Scalar(10,255,255),redLow);
        Core.inRange(hsv,new Scalar(170,95,55),new Scalar(179,255,255),redHigh);
        Core.bitwise_or(redLow,redHigh,redMask);
        // Same eight columns and upper band as the video experiment.
        for(int i=0;i<8;i++) {
            int x0=10+(132*i)/8, x1=10+(132*(i+1))/8;
            Mat band=new Mat(redMask,new Rect(x0,40,x1-x0,45));
            double fraction;
            try { fraction=Core.countNonZero(band)/(double)((x1-x0)*45); }
            finally { band.release(); }
            if(fraction<.35) return false;
        }
        return true;
    }
    private boolean sceneCut() {
        Imgproc.cvtColor(image,gray,Imgproc.COLOR_BGR2GRAY);
        Imgproc.resize(gray,sceneSmall,SCENE_SIZE,0,0,Imgproc.INTER_LINEAR);
        boolean cut=false;
        if(hasScenePrevious) {
            Core.absdiff(sceneSmall,scenePrevious,sceneDelta);
            cut=Core.mean(sceneDelta).val[0]>14;
        }
        sceneSmall.copyTo(scenePrevious);
        hasScenePrevious=true;
        return cut;
    }
    public Detection detect(Mat rgba, int screenW, int screenH, long now) {
        count=0;
        if(screenW<=0 || screenH<=0 || rgba.cols()<screenW || rgba.rows()<screenH) return null;
        history.prune(now);
        if(lastWidth!=screenW || lastHeight!=screenH) {
            reset(); lastWidth=screenW; lastHeight=screenH;
        }
        int left=(screenW*DetectionRegion.LEFT+99)/100;
        int top=(screenH*DetectionRegion.TOP+99)/100;
        int right=screenW*DetectionRegion.RIGHT/100;
        int bottom=screenH*DetectionRegion.BOTTOM/100;
        if(right<=left || bottom<=top) return null;
        Mat region=new Mat(rgba,new Rect(left,top,right-left,bottom-top));
        try {
            Imgproc.resize(region,scaled,new Size(RW,RH),0,0,Imgproc.INTER_LINEAR);
            Imgproc.cvtColor(scaled,image,Imgproc.COLOR_RGBA2BGR);
        } finally { region.release(); }
        ArrayList<Candidate> cs=candidates();
        // Rank all peaks cheaply, then run the full forest on the most promising ones.
        for(int i=0;i<cs.size();i++) {
            Candidate c=cs.get(i); c.index=i;
            cheapFeatures(c.x,c.y,featureCache[i]);
            c.gateScore=gate.predict(featureCache[i]);
            c.selected=c.gateScore>=GATE_THRESHOLD;
        }
        ArrayList<Candidate> ranked=new ArrayList<>(cs);
        ranked.sort(Comparator.comparingDouble((Candidate c)->c.gateScore).reversed()
            .thenComparingInt(c->c.index));
        for(int i=0;i<Math.min(MIN_FULL_CANDIDATES,ranked.size());i++) ranked.get(i).selected=true;
        boolean cut=sceneCut();
        boolean banner=announcementBanner();
        ArrayList<BallTrackletSelector.Observation> observations=new ArrayList<>();
        count=0;
        if(!banner) {
            for(Candidate c:cs) {
                if(!c.selected) continue;
                count++;
                float[] feature=featureCache[c.index];
                fullFeatures(c.x,c.y,now,feature);
                double p=model.predict(feature);
                if(p>=.18) observations.add(new BallTrackletSelector.Observation(now,c.x,c.y,p));
            }
            observations.sort(Comparator.comparingDouble((BallTrackletSelector.Observation o)->o.score).reversed());
            if(observations.size()>25) observations.subList(25,observations.size()).clear();
        }
        BallTrackletSelector.Observation hit=selector.select(observations,banner,cut);
        // Keep only the cropped ROI, including during banners, for model features.
        history.append(image,now);
        return hit==null ? null :
            new Detection(left+hit.x*(right-left)/(float)RW,
                          top+hit.y*(bottom-top)/(float)RH,hit.score,selector.observations());
    }
    public void reset() {
        history.clear();
        selector.reset();
        hasScenePrevious=false;
        count=0; lastWidth=0; lastHeight=0;
    }
    public void close() {
        reset();
        for(Mat m:work) m.release();
    }
}
