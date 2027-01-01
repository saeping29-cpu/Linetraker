package com.example.linetracker;

import android.content.Context;
import android.os.Handler;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.zip.GZIPInputStream;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Size;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

/** Learned frame-by-frame detector over the fixed 152 x 275 ROI. */
public final class ForestBallDetector {
    private static final int W=BallFrameFeatures.W,H=BallFrameFeatures.H,N=W*H;
    private static final Size ROI_SIZE=new Size(W,H), AUTO=new Size(0,0), SCENE_SIZE=new Size(38,69),
        HALF_SIZE=new Size(76,138);
    private static final double[] SIGMAS={1.3,2.5,5,9};
    private final BallForest model;
    private final byte[] cameraTemplates=new byte[24*8*12*3],cameraSample=new byte[8*12*3];
    private final Mat cameraSmall=new Mat();
    private final RegionFrameHistory history;
    private final BallFrameFeatures features=new BallFrameFeatures();
    private final TentativeBallSelector selector=new TentativeBallSelector();
    private final ReleaseBallTracker releaseTracker=new ReleaseBallTracker();
    private final boolean temporalEnabled;
    private final boolean enhanced;
    private final NeuralPatchModel neural;
    private final TemporalMotionAttention attention=new TemporalMotionAttention();
    private final float[] attentionValues=new float[N],attentionPeaks=new float[N];
    private final boolean[] originalChosen=new boolean[N];
    private final Mat attentionMat=new Mat();
    private final TemporalBallTracker temporalTracker;
    private final TemporalCandidateMap temporalMap=new TemporalCandidateMap();
    private TemporalBallTracker.Track temporalRelease;
    public TemporalBallTracker.Track temporalRelease(){return temporalRelease;}
    private ReleaseBallTracker.Result timingRelease;
    private BallStreak.Shape timingShape;
    public ReleaseBallTracker.Result timingRelease(){return timingRelease;}
    public BallStreak.Shape timingShape(){return timingShape;}
    private final GameStrikeZoneDetector zoneDetector=new GameStrikeZoneDetector();
    private final GameGuessHitDetector guessDetector=new GameGuessHitDetector();
    private final BallRingRadius ringRadius=new BallRingRadius();
    private final NativeBallRadius nativeRadius=new NativeBallRadius();
    private final byte[] radiusPatch=new byte[81*81*4];
    private final BallStreak streak=new BallStreak();
    private final Mat scaled=new Mat(),image=new Mat(),gray=new Mat(),fl=new Mat(),base=new Mat(),blur=new Mat(),
        diff=new Mat(),dog=new Mat(),motion=new Mat(),motionRank=new Mat(),dilated=new Mat(),
        kernel=Mat.ones(3,3,CvType.CV_8U),hsv=new Mat(),
        smallBase=new Mat(),smallBlur=new Mat(),sceneSmall=new Mat(),scenePrevious=new Mat(),sceneDelta=new Mat(),
        redLow=new Mat(),redHigh=new Mat(),redMask=new Mat();
    private final Mat[] work={scaled,image,gray,fl,base,blur,diff,dog,motion,motionRank,dilated,kernel,hsv,
        smallBase,smallBlur,sceneSmall,scenePrevious,sceneDelta,redLow,redHigh,redMask,cameraSmall};
    private final float[] pixels=new float[N],dogValues=new float[N],
        motionValues=new float[N],rankValues=new float[N],dilatedValues=new float[N],
        feature=new float[BallFrameFeatures.N];
    private float[] p1=new float[N],p2=new float[N];
    private long t1=-1,t2=-1;
    private final byte[] hsvValues=new byte[3*N];
    private final boolean[] chosen=new boolean[N];
    private boolean hasScenePrevious;
    private boolean trajectoryBlocked;
    private int count,lastWidth,lastHeight;
    private long blurNs,modelNs;
    public long lastBlurNs(){return blurNs;}
    public long lastModelNs(){return modelNs;}
    private static final class Peak {
        final int at;final float score;
        Peak(int at,float score){this.at=at;this.score=score;}
    }
    public static final class Detection {
        public final float x,y,radius;
        public final double score;
        public final long releaseId;
        public final BallStreak.Shape shape;
        public final long[] observedTimes;
        public final float[] observedX,observedY;
        public final double[] observedScores;
        Detection(float x,float y,float radius,long releaseId,List<BallTrackletSelector.Observation> points,BallStreak.Shape shape, float refinedX,float refinedY) {
            this.shape=shape;
            BallTrackletSelector.Observation p=points.get(points.size()-1);
            this.x=x;this.y=y;this.radius=radius;this.score=p.score;this.releaseId=releaseId;
            int n=points.size();
            observedTimes=new long[n];observedX=new float[n];observedY=new float[n];observedScores=new double[n];
            for(int i=0;i<n;i++){
                p=points.get(i);
                observedTimes[i]=p.time;observedX[i]=p.x;observedY[i]=p.y;observedScores[i]=p.score;
            }
            observedX[n-1]=refinedX;observedY[n-1]=refinedY;
        }
    }
    public ForestBallDetector(Context context,Handler handler,boolean temporalEnabled) throws IOException {
        this(context,handler,temporalEnabled,false);
    }
    public ForestBallDetector(Context context,Handler handler,boolean temporalEnabled,boolean enhanced) throws IOException {
        this(context,handler,temporalEnabled,enhanced,false);
    }
    public ForestBallDetector(Context context,Handler handler,boolean temporalEnabled,boolean enhanced,boolean neuralEnabled) throws IOException {
        this.temporalEnabled=temporalEnabled;
        this.enhanced=enhanced;
        NeuralPatchModel loaded=null;
        if(neuralEnabled)try {
            loaded=new NeuralPatchModel(java.util.Base64.getMimeDecoder().wrap(context.getAssets().open("neural_patch_v1.b64")));
        } catch(IOException | IllegalArgumentException e) {
            android.util.Log.w("LineTracker","Neural patch model unavailable; using v22",e);
        }
        neural=loaded;
        temporalTracker=new TemporalBallTracker(false,enhanced);
        history=new RegionFrameHistory(handler);
        model=new BallForest(new GZIPInputStream(context.getAssets().open("ball_frame_v6.dat")));
        if(model.featureCount!=BallFrameFeatures.N) throw new IOException("Unexpected v6 feature count");
        try(InputStream in=context.getAssets().open("ball_scene_v6.bin")) {
            int offset=0;
            while(offset<cameraTemplates.length) {
                int n=in.read(cameraTemplates,offset,cameraTemplates.length-offset);
                if(n<0) throw new IOException("Incomplete camera reference");
                offset+=n;
            }
            if(in.read()!=-1) throw new IOException("Unexpected camera reference size");
        }
    }
    public int candidateCount(){return count;}
    public boolean isTrajectoryBlocked(){return trajectoryBlocked;}
    public GameStrikeZoneDetector.Zone strikeZone(long now){return zoneDetector.current(now);}
    public GameGuessHitDetector.Reading guessReading(long now){
        return trajectoryBlocked?null:guessDetector.reading(now);
    }
    private float[] past(int offset,long now) {
        long t=offset==0?t1:t2;
        return t<0 || now<=t || now-t>500?null:(offset==0?p1:p2);
    }
    private void remember(long now) {
        // Keep the requested one-second cropped image history. Cache the two
        // grayscale frames already computed for the next feature extraction.
        history.append(image,now);
        float[] swap=p2;p2=p1;p1=swap;
        t2=t1;t1=now;
        System.arraycopy(pixels,0,p1,0,N);
    }
    /** Global peaks and the strongest three in every tile. Spatial quota avoids scoreboard crowding. */
    private void peaks(Mat map,float[] values,float threshold,int globalBudget) {
        Imgproc.dilate(map,dilated,kernel);
        map.get(0,0,values);dilated.get(0,0,dilatedValues);
        ArrayList<Peak> all=new ArrayList<>();
        for(int i=0;i<N;i++) if(values[i]>threshold && values[i]==dilatedValues[i])
            all.add(new Peak(i,values[i]));
        all.sort(Comparator.comparingDouble((Peak p)->p.score).reversed().thenComparingInt(p->p.at));
        int[] tiles=new int[24];int global=0;
        for(Peak p:all) {
            int x=p.at%W,y=p.at/W,tile=(y/46)*4+x/38;
            if(global++<globalBudget || tiles[tile]<3) chosen[p.at]=true;
            tiles[tile]++;
        }
    }
    private boolean cut() {
        Imgproc.resize(gray,sceneSmall,SCENE_SIZE,0,0,Imgproc.INTER_LINEAR);
        boolean result=false;
        if(hasScenePrevious) {Core.absdiff(sceneSmall,scenePrevious,sceneDelta);result=Core.mean(sceneDelta).val[0]>14;}
        sceneSmall.copyTo(scenePrevious);hasScenePrevious=true;
        return result;
    }
    /** Coarse camera compatibility guard, trained only on earlier labeled pitching frames. */
    private boolean pitchCamera() {
        Imgproc.resize(image,cameraSmall,new Size(8,12),0,0,Imgproc.INTER_AREA);
        cameraSmall.get(0,0,cameraSample);
        for(int k=0;k<24;k++) {
            int sum=0,offset=k*cameraSample.length;
            for(int i=0;i<cameraSample.length;i++)
                sum+=Math.abs((cameraSample[i]&255)-(cameraTemplates[offset+i]&255));
            if(sum<=28*cameraSample.length)return true;
        }
        return false;
    }
    private boolean banner() {
        Core.inRange(hsv,new Scalar(0,95,55),new Scalar(10,255,255),redLow);
        Core.inRange(hsv,new Scalar(170,95,55),new Scalar(179,255,255),redHigh);
        Core.bitwise_or(redLow,redHigh,redMask);
        for(int i=0;i<8;i++) {
            int a=10+(132*i)/8,b=10+(132*(i+1))/8;
            Mat band=new Mat(redMask,new Rect(a,40,b-a,45));
            try {if(Core.countNonZero(band)/(double)((b-a)*45)<.35)return false;}
            finally {band.release();}
        }
        return true;
    }
    public Detection detect(Mat rgba,int screenW,int screenH,long now) {
        count=0;blurNs=modelNs=0;trajectoryBlocked=true;timingRelease=null;timingShape=null;temporalRelease=null;
        if(screenW<=0 || screenH<=0 || rgba.cols()<screenW || rgba.rows()<screenH)return null;
        if(lastWidth!=screenW || lastHeight!=screenH){reset();lastWidth=screenW;lastHeight=screenH;}
        history.prune(now);
        int left=(screenW*DetectionRegion.LEFT+99)/100,top=(screenH*DetectionRegion.TOP+99)/100,
            right=screenW*DetectionRegion.RIGHT/100,bottom=screenH*DetectionRegion.BOTTOM/100;
        if(right<=left || bottom<=top)return null;
        Mat roi=new Mat(rgba,new Rect(left,top,right-left,bottom-top));
        try {Imgproc.resize(roi,scaled,ROI_SIZE,0,0,Imgproc.INTER_LINEAR);Imgproc.cvtColor(scaled,image,Imgproc.COLOR_RGBA2BGR);}
        finally {roi.release();}
        Imgproc.cvtColor(image,gray,Imgproc.COLOR_BGR2GRAY);gray.convertTo(fl,CvType.CV_32F);
        fl.get(0,0,pixels);
        Imgproc.cvtColor(image,hsv,Imgproc.COLOR_BGR2HSV);hsv.get(0,0,hsvValues);
        boolean sceneCut=cut(),block=banner() || !pitchCamera();
        trajectoryBlocked=block || sceneCut;
        if(block)zoneDetector.reset();
        else if(!sceneCut)zoneDetector.update(hsvValues,now);
        if(block || sceneCut)guessDetector.reset();
        else guessDetector.update(hsvValues,zoneDetector.current(now),now);
        if(block || sceneCut){
            selector.reset();releaseTracker.reset();temporalTracker.reset();remember(now);return null;
        }
        float[] previous=past(0,now),previous2=past(1,now);
        long blurStart=System.nanoTime();
        Imgproc.GaussianBlur(fl,base,AUTO,.6);
        // Wide blurs need a large kernel. Compute those two scales on a
        // half-resolution image and interpolate back to the detector grid.
        Imgproc.resize(base,smallBase,HALF_SIZE,0,0,Imgproc.INTER_AREA);
        boolean first=true;
        for(double sigma:SIGMAS) {
            if(sigma>=5) {
                Imgproc.GaussianBlur(smallBase,smallBlur,AUTO,sigma*.5);
                Imgproc.resize(smallBlur,blur,ROI_SIZE,0,0,Imgproc.INTER_LINEAR);
            } else Imgproc.GaussianBlur(base,blur,AUTO,sigma);
            Core.subtract(base,blur,diff);
            if(first){diff.copyTo(dog);first=false;}else Core.max(dog,diff,dog);
        }
        blurNs=System.nanoTime()-blurStart;
        Arrays.fill(chosen,false);
        peaks(dog,dogValues,1.5f,130);
        if(previous!=null) {
            for(int i=0;i<N;i++) motionValues[i]=Math.max(0,pixels[i]-previous[i]);
            motion.create(H,W,CvType.CV_32F);motion.put(0,0,motionValues);
            Imgproc.GaussianBlur(motion,motion,AUTO,.6);motion.get(0,0,motionValues);
            for(int i=0;i<N;i++)rankValues[i]=motionValues[i]*Math.max(0,Math.min(1,dogValues[i]/5));
            motionRank.create(H,W,CvType.CV_32F);motionRank.put(0,0,rankValues);
            peaks(motionRank,rankValues,2f,80);
        } else Arrays.fill(motionValues,0);
        long modelStart=System.nanoTime();
        List<BallTrackletSelector.Observation> candidates=new ArrayList<>();
        // x-major order matches the reproducible Python training/evaluation.
        for(int x=0;x<W;x++) for(int y=0;y<H;y++) {
            if(!chosen[y*W+x])continue;
            features.fill(feature,pixels,hsvValues,previous,previous2,dogValues,motionValues,x,y);
            double score=model.predict(feature);count++;
            if(score>=.20)candidates.add(new BallTrackletSelector.Observation(now,x,y,score));
        }

        ReleaseBallTracker.Result release=releaseTracker.select(candidates,zoneDetector.current(now),now);
        if(temporalEnabled){
            var zone=zoneDetector.current(now);
            if(zone==null)temporalTracker.reset();
            else if(enhanced && previous!=null && previous2!=null){
                // The legacy display detector keeps its original candidates.
                // Additional motion proposals are used for timing only.
                List<BallTrackletSelector.Observation> temporalCandidates=new ArrayList<>(candidates);
                System.arraycopy(chosen,0,originalChosen,0,N);
                attention.map(pixels,previous,previous2,dogValues,W,H,attentionValues);
                attentionMat.create(H,W,CvType.CV_32F);
                attentionMat.put(0,0,attentionValues);
                Arrays.fill(chosen,false);
                peaks(attentionMat,attentionPeaks,.20f,40);
                int extra=0;
                for(int i=0;i<N&&extra<48;i++){
                    if(!chosen[i]||originalChosen[i])continue;
                    int x=i%W,y=i/W;
                    features.fill(feature,pixels,hsvValues,previous,previous2,dogValues,motionValues,x,y);
                    double score=model.predict(feature);count++;extra++;
                    if(score>=.20)temporalCandidates.add(new BallTrackletSelector.Observation(now,x,y,score));
                }
                if(neural!=null){
                    List<BallTrackletSelector.Observation> ranked=new ArrayList<>(temporalCandidates.size());
                    for(var p:temporalCandidates)ranked.add(neural.rescore(p,pixels,previous,previous2,W,H));
                    temporalCandidates=ranked;
                }
                temporalRelease=temporalTracker.update(temporalMap.build(temporalCandidates,pixels,
                    previous,previous2,W,H,attentionValues),zone,now);
            } else temporalRelease=temporalTracker.update(temporalMap.build(candidates,pixels,previous,previous2,W,H),zone,now);
        }
        timingRelease=release!=null?release:releaseTracker.tentative(now);
        if(timingRelease!=null){
            var pt=timingRelease.points.get(timingRelease.points.size()-1);
            timingShape=streak.measure(pixels,W,H,pt.x,pt.y);
        }
        BallTrackletSelector.Observation fallback=selector.select(candidates);
        // Tentative points are for display only and cannot drive a swing.
        if(release==null && fallback==null){modelNs=System.nanoTime()-modelStart;remember(now);return null;}
        List<BallTrackletSelector.Observation> points=release!=null?release.points:Collections.singletonList(fallback);
        BallTrackletSelector.Observation hit=points.get(points.size()-1);
        // Report the measured peak. Local forest rescoring did not improve
        // held-out detection and adds eight descriptor evaluations per lock.
        float rx=hit.x,ry=hit.y;
        modelNs=System.nanoTime()-modelStart;
        remember(now);
        float sx=left+rx*(right-left)/(float)W,sy=top+ry*(bottom-top)/(float)H;
        float hint=ringRadius.estimate(pixels,W,H,hit.x,hit.y)*
            Math.min((right-left)/(float)W,(bottom-top)/(float)H);
        float radius=Math.max(2,Math.min(32,hint*.70f));
        // Read only a small native-resolution patch. Timing and detector coordinates stay unchanged.
        int px=Math.round(sx)-40,py=Math.round(sy)-40;
        if(px>=0 && py>=0 && px+81<=rgba.cols() && py+81<=rgba.rows()){
            Mat patch=new Mat(rgba,new Rect(px,py,81,81));
            try {
                patch.get(0,0,radiusPatch);
                double measured=nativeRadius.estimate(radiusPatch,81,81,sx-px,sy-py,radius);
                if(Double.isFinite(measured))radius=(float)measured;
            } finally {patch.release();}
        }
        return new Detection(left+rx*(right-left)/(float)W,top+ry*(bottom-top)/(float)H,
            radius,release!=null?release.id:0,points,release!=null?timingShape:null,rx,ry);
    }
    public void reset(){temporalRelease=null;temporalTracker.reset();timingRelease=null;timingShape=null;history.clear();zoneDetector.reset();guessDetector.reset();releaseTracker.reset();t1=t2=-1;selector.reset();hasScenePrevious=false;trajectoryBlocked=true;count=0;lastWidth=lastHeight=0;}
    public void close(){attentionMat.release();reset();for(Mat m:work)m.release();}
}


