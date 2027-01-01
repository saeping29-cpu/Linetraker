package com.example.linetracker;
import java.io.*;import java.util.*;import java.util.zip.GZIPInputStream;
/** Approximate offline ROI pixel replay. Labels are used only for scoring.
 * Feature extraction and DoG are prepared by prepare_temporal_replay.py. */
public final class MultiVideoReplay {
    static final int W=152,H=275,N=W*H;
    static final GameStrikeZoneDetector.Zone Z=new GameStrikeZoneDetector.Zone(31,92,121,211,70);
    static final class Stats {
        int positive,hit,falseHit,output,absent;
        void add(BallTrackletSelector.Observation p,float x,float y,boolean valid){
            if(!valid)return;boolean visible=Float.isFinite(x)&&Float.isFinite(y);
            if(visible)positive++;else absent++;
            if(p!=null){output++;if(visible&&Math.hypot(x-p.x,y-p.y)<=10)hit++;else falseHit++;}
        }
        public String toString(){return "matched="+hit+"/"+positive+" false="+falseHit+" output="+output+" absent="+absent;}
    }
    static List<Integer> peaks(float[] a){
        ArrayList<Integer> all=new ArrayList<>();
        for(int y=1;y<H-1;y++)for(int x=1;x<W-1;x++){
            int i=y*W+x;if(a[i]<=.20f)continue;
            boolean ok=true;
            for(int dy=-1;dy<=1&&ok;dy++)for(int dx=-1;dx<=1;dx++)
                if(a[i+dy*W+dx]>a[i]){ok=false;break;}
            if(ok)all.add(i);
        }
        all.sort(Comparator.<Integer>comparingDouble(i->a[i]).reversed().thenComparingInt(i->i));
        int[] tiles=new int[24];ArrayList<Integer> out=new ArrayList<>();int global=0;
        for(int i:all){int tile=(i/W/46)*4+(i%W)/38;if(global++<40||tiles[tile]<3)out.add(i);tiles[tile]++;}
        return out;
    }
    public static void main(String[] args)throws Exception{
        var forest=new BallForest(new GZIPInputStream(new FileInputStream(args[0])));
        var features=new BallFrameFeatures();var map=new TemporalCandidateMap();var attention=new TemporalMotionAttention();
        var old=new TemporalBallTracker();var newer=new TemporalBallTracker(false,true);
        var neuralTracker=new TemporalBallTracker(false,true);
        var net=new NeuralPatchModel(new FileInputStream(args[1]));
        var aStats=new Stats();var bStats=new Stats();var cStats=new Stats();
        var oldNeuralStats=new Stats(); var oldNeuralTracker=new TemporalBallTracker(false,true);
        var oldNet=new NeuralPatchModel(new FileInputStream(args[2]));
        int cutoff=Integer.parseInt(args[3]);
        var in=new DataInputStream(new BufferedInputStream(System.in,1<<18));
        float[] previous=null,previous2=null,f=new float[427],heat=new float[N];long last=-1;int frames=0;
        while(true){
            long t;try{t=in.readLong();}catch(EOFException e){break;}
            float x=in.readFloat(),y=in.readFloat();boolean valid=in.readBoolean();int n=in.readInt();int[] pks=new int[n];
            for(int i=0;i<n;i++)pks[i]=in.readInt();
            float[] g=new float[N],dog=new float[N],motion=new float[N];byte[] hsv=new byte[N*3];
            for(float[] ar:new float[][]{g,dog,motion})for(int i=0;i<N;i++)ar[i]=in.readFloat();
            in.readFully(hsv);
            if(last<0||t-last>500||t<=last){previous=previous2=null;old.reset();newer.reset();neuralTracker.reset();oldNeuralTracker.reset();}
            ArrayList<BallTrackletSelector.Observation> base=new ArrayList<>();boolean[] used=new boolean[N];
            for(int at:pks){
                used[at]=true;features.fill(f,g,hsv,previous,previous2,dog,motion,at%W,at/W);
                double score=forest.predict(f);
                if(score>=.2)base.add(new BallTrackletSelector.Observation(t,at%W,at/W,score));
            }
            var extra=new ArrayList<>(base);
            attention.map(g,previous,previous2,dog,W,H,heat);
            int count=0;
            for(int at:peaks(heat)){
                if(used[at]||count>=48)continue;count++;
                features.fill(f,g,hsv,previous,previous2,dog,motion,at%W,at/W);
                double score=forest.predict(f);
                if(score>=.2)extra.add(new BallTrackletSelector.Observation(t,at%W,at/W,score));
            }
            var a=old.update(map.build(base,g,previous,previous2,W,H),Z,t);
            var b=newer.update(map.build(extra,g,previous,previous2,W,H,heat),Z,t);
            var rescored=new ArrayList<BallTrackletSelector.Observation>();
            for(var q:extra)rescored.add(net.rescore(q,g,previous,previous2,W,H));
            var c=neuralTracker.update(map.build(rescored,g,previous,previous2,W,H,heat),Z,t);
            var oldRescored=new ArrayList<BallTrackletSelector.Observation>();
            for(var q:extra)oldRescored.add(oldNet.rescore(q,g,previous,previous2,W,H));
            var oldNeural=oldNeuralTracker.update(map.build(oldRescored,g,previous,previous2,W,H,heat),Z,t);
            boolean score=valid && frames>=cutoff;
            oldNeuralStats.add(oldNeural==null?null:oldNeural.samples.get(oldNeural.samples.size()-1).point,x,y,score);
            cStats.add(c==null?null:c.samples.get(c.samples.size()-1).point,x,y,score);
            aStats.add(a==null?null:a.samples.get(a.samples.size()-1).point,x,y,score);
            bStats.add(b==null?null:b.samples.get(b.samples.size()-1).point,x,y,score);
            previous2=previous;previous=g;last=t;frames++;
        }
        System.out.println("frames="+frames+" v21="+aStats+" v22="+bStats+" v23="+oldNeuralStats+" v24="+cStats);
    }
}
