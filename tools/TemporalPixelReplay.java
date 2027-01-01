package com.example.linetracker;
import java.io.*;import java.util.*;import java.util.zip.GZIPInputStream;

/** Offline approximate image replay, no use of ground truth in detection. */
public final class TemporalPixelReplay {
    static final int W=152,H=275,N=W*H;
    static final GameStrikeZoneDetector.Zone Z=new GameStrikeZoneDetector.Zone(31,92,121,211,70);
    static final class Stats {
        int positive,hit,falseHit,output,absent;
        void record(BallTrackletSelector.Observation p,float x,float y,boolean valid){
            if(!valid)return;boolean visible=Float.isFinite(x)&&Float.isFinite(y);
            if(visible)positive++;else absent++;
            if(p!=null){output++;if(visible&&Math.hypot(x-p.x,y-p.y)<=10)hit++;else falseHit++;}
        }
        public String toString(){return "matched="+hit+"/"+positive+" false="+falseHit+" output="+output+" absent="+absent;}
    }
    public static void main(String[] args)throws Exception{
        BallForest forest=new BallForest(new GZIPInputStream(new FileInputStream(args[0])));
        var features=new BallFrameFeatures();var map=new TemporalCandidateMap();var baseline=new ReleaseBallTracker();var temporal=new TemporalBallTracker();
        var statsOld=new Stats();var statsNew=new Stats();var statsPeak=new Stats();
        var in=new DataInputStream(new BufferedInputStream(System.in,1<<18));
        float[] previous=null,previous2=null,f=new float[427];long last=-1;
        int frames=0;
        while(true){
            long t;try{t=in.readLong();}catch(EOFException e){break;}
            float x=in.readFloat(),y=in.readFloat();boolean valid=in.readBoolean();int n=in.readInt();int[] peaks=new int[n];
            for(int i=0;i<n;i++)peaks[i]=in.readInt();
            float[] g=new float[N],dog=new float[N],motion=new float[N];byte[] hsv=new byte[N*3];
            for(float[] a:new float[][]{g,dog,motion})for(int j=0;j<N;j++)a[j]=in.readFloat();
            in.readFully(hsv);
            if(last<0||t-last>500||t<=last){previous=previous2=null;baseline.reset();temporal.reset();}
            ArrayList<BallTrackletSelector.Observation> candidates=new ArrayList<>();BallTrackletSelector.Observation peak=null;
            for(int at:peaks){
                features.fill(f,g,hsv,previous,previous2,dog,motion,at%W,at/W);
                double score=forest.predict(f);
                if(score>=.2){var p=new BallTrackletSelector.Observation(t,at%W,at/W,score);candidates.add(p);if(peak==null||p.score>peak.score)peak=p;}
            }
            var old=baseline.select(candidates,Z,t);if(old==null)old=baseline.tentative(t);
            var newer=temporal.update(map.build(candidates,g,previous,previous2,W,H),Z,t);
            statsOld.record(old==null?null:old.points.get(old.points.size()-1),x,y,valid);
            statsNew.record(newer==null?null:newer.samples.get(newer.samples.size()-1).point,x,y,valid);
            statsPeak.record(peak,x,y,valid);
            previous2=previous;previous=g;last=t;frames++;
        }
        System.out.println("frames="+frames+" raw highest="+statsPeak+" v18 timing="+statsOld+" v19 temporal="+statsNew);
    }
}
