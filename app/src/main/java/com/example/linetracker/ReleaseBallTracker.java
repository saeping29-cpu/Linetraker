package com.example.linetracker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;

/** Causal, measured-point tracklets seeded near the pitcher's release area.
 * This is a screen-space release hypothesis, not a pose or game-engine signal.
 */
public final class ReleaseBallTracker {
    private static final int MAX_PATHS=24, MAX_POINTS=7;
    private static final long MAX_GAP_MS=70, LOCKED_GAP_MS=125;
    private static final class Path {
        final long id;
        final ArrayList<BallTrackletSelector.Observation> points;
        final double penalty, origin, cachedRank;
        Path(long id,ArrayList<BallTrackletSelector.Observation> points,double penalty,double origin) {
            this.id=id;this.points=points;this.penalty=penalty;this.origin=origin;
            double sum=0;
            for(BallTrackletSelector.Observation p:points)sum+=p.score;
            cachedRank=sum/points.size()+.20*Math.min(points.size(),5)
                +.012*Math.min(Math.max(0,travel()),40)-penalty-.08*origin;
        }
        BallTrackletSelector.Observation last(){return points.get(points.size()-1);}
        double travel(){return last().y-points.get(0).y;}
        boolean confirmed(){
            return points.size()>=3 && last().time-points.get(0).time>=12 && travel()>=4;
        }
        double rank(){return cachedRank;}
    }
    public static final class Result {
        public final long id;
        public final List<BallTrackletSelector.Observation> points;
        private Result(Path path){id=path.id;points=new ArrayList<>(path.points);}
    }
    private List<Path> paths=new ArrayList<>();
    private long nextId=1, lockedId=-1, lastLocked=-1;

    public void reset(){paths.clear();lockedId=lastLocked=-1;}
    public boolean locked(){return lockedId>=0;}

    private static double origin(BallTrackletSelector.Observation c,GameStrikeZoneDetector.Zone z){
        if(z==null || c.score<.30 || c.y<4 || c.y>=z.bottom)return Double.POSITIVE_INFINITY;
        double center=(z.left+z.right)*.5, half=Math.max(26,(z.right-z.left)*.65);
        double x=Math.abs(c.x-center)/half;
        double y=(c.y-z.top)/55.0;
        if(x>1 || y< -1 || y> .65)return Double.POSITIVE_INFINITY;
        return Math.min(1,x*.65+Math.abs(y)*.35);
    }
    private static long gapLimit(Path p){
        if(p.confirmed())return LOCKED_GAP_MS;
        if(p.points.size()==2 && p.points.get(0).score>=.50 && p.last().score>=.50 &&
            p.travel()>=3)return 105;
        return MAX_GAP_MS;
    }
    private static double extension(Path p,BallTrackletSelector.Observation c){
        BallTrackletSelector.Observation a=p.last();
        long dt=c.time-a.time;
        boolean bridge=dt>MAX_GAP_MS;
        if(dt<=0 || dt>gapLimit(p) || c.score<(bridge?(p.confirmed()?.32:.50):.23))return -1;
        double dx=c.x-a.x,dy=c.y-a.y;
        if(dy<.5 || Math.abs(dx)>2.8*dt+4 || dy>2.8*dt+4)return -1;
        double d=Math.hypot(dx,dy);
        if(d<.8 || dy<.5 || dy<Math.abs(dx)*.15 || d>2.8*dt+4)return -1;
        double penalty=Math.max(0,dt-30)*.002 + .035*Math.abs(dx)/Math.max(1,dy);
        if(p.points.size()>=2){
            BallTrackletSelector.Observation b=p.points.get(p.points.size()-2);
            long dt0=a.time-b.time;
            if(dt0<=0)return -1;
            double ux=a.x-b.x,uy=a.y-b.y,u=Math.hypot(ux,uy);
            if(u<.5)return -1;
            double cos=(ux*dx+uy*dy)/(u*d),speed=(d/dt)/(u/dt0);
            if(cos<.15 || speed<.25 || speed>6)return -1;
            // Long gaps are allowed only for established, consistent motion.
            if(bridge && (cos<.65 || speed<.45 || speed>2.8 ||
                Math.hypot(dx-ux*dt/dt0,dy-uy*dt/dt0)>Math.max(9, d*.65)))return -1;
            penalty+=(1-Math.min(1,cos))*.12+Math.abs(Math.log(speed))*.015;
        }
        return penalty;
    }
    private static Path extend(Path p,BallTrackletSelector.Observation c,double extra){
        ArrayList<BallTrackletSelector.Observation> pts=new ArrayList<>(p.points);
        pts.add(c);
        while(pts.size()>MAX_POINTS || c.time-pts.get(0).time>210)pts.remove(0);
        return new Path(p.id,pts,Math.min(.4,p.penalty+extra),p.origin);
    }
    /** A strictly gated two-point candidate for the timing path only. */
    public Result tentative(long now) {
        if(lockedId>=0)return null;
        Path best=null;
        for(Path p:paths){
            if(p.last().time!=now||p.points.size()<2||p.confirmed())continue;
            var a=p.points.get(p.points.size()-2);var b=p.last();
            long dt=b.time-a.time;double dx=b.x-a.x,dy=b.y-a.y;
            if(a.score<.65||b.score<.65||dt<12||dt>100||dy<5||
                Math.abs(dx)>Math.max(5,dy*1.1)||dy/dt<.12)continue;
            if(best==null||p.rank()>best.rank())best=p;
        }
        if(best==null)return null;
        // Ambiguous separate hypotheses must wait for another observation.
        for(Path p:paths){
            if(p==best||p.id==best.id||p.last().time!=now||p.points.size()<2)continue;
            var a=p.points.get(p.points.size()-2);var b=p.last();
            if(a.score<.65||b.score<.65||b.y-a.y<5)continue;
            if(p.rank()>=best.rank()-.12&&Math.hypot(b.x-best.last().x,b.y-best.last().y)>5)
                return null;
        }
        return new Result(best);
    }
    public Result select(List<BallTrackletSelector.Observation> candidates,
                         GameStrikeZoneDetector.Zone zone,long now){
        if(zone==null){reset();return null;}
        if(lockedId>=0 && (now<lastLocked || now-lastLocked>LOCKED_GAP_MS)){
            lockedId=lastLocked=-1;
        }
        ArrayList<Path> next=new ArrayList<>();
        for(Path p:paths)if(now>=p.last().time && now-p.last().time<=gapLimit(p))next.add(p);
        for(BallTrackletSelector.Observation c:candidates){
            if(c.time!=now || !Double.isFinite(c.score) || c.score<.23 ||
               c.x<0 || c.x>=152 || c.y<0 || c.y>=275)continue;
            Path best=null;
            double bestCost=0,bestRank=-Double.MAX_VALUE;
            for(Path p:paths){
                if(c.time-p.last().time>MAX_GAP_MS && lockedId>=0 && p.id!=lockedId)continue;
                double cost=extension(p,c);
                if(cost<0)continue;
                double rank=p.rank()-cost;
                if(rank>bestRank){best=p;bestCost=cost;bestRank=rank;}
            }
            if(best!=null)next.add(extend(best,c,bestCost));
            else {
                double o=origin(c,zone);
                if(Double.isFinite(o)){
                    ArrayList<BallTrackletSelector.Observation> pts=new ArrayList<>();
                    pts.add(c);next.add(new Path(nextId++,pts,0,o));
                }
            }
        }
        // Prefer an existing lock, then retain diverse origin hypotheses.
        next.sort(Comparator.<Path>comparingDouble(p->p.rank()+
            (p.id==lockedId?2:0)).reversed());
        ArrayList<Path> kept=new ArrayList<>();
        HashMap<Long,Integer> ids=new HashMap<>();
        for(Path p:next){
            if(ids.getOrDefault(p.id,0)>=3)continue;
            boolean duplicate=false;
            for(Path k:kept)if(k.last().time==p.last().time &&
                Math.hypot(k.last().x-p.last().x,k.last().y-p.last().y)<2.5){
                duplicate=true;break;
            }
            if(!duplicate){kept.add(p);ids.put(p.id,ids.getOrDefault(p.id,0)+1);}
            if(kept.size()>=MAX_PATHS)break;
        }
        paths=kept;
        Path best=null, alternative=null;
        for(Path p:paths){
            if(p.last().time!=now || !p.confirmed())continue;
            if(lockedId>=0 && p.id!=lockedId){
                if(alternative==null||p.rank()>alternative.rank())alternative=p;
                continue;
            }
            if(best==null || p.rank()>best.rank())best=p;
        }
        // Recovery must not starve a new, independently confirmed release.
        // After the original 70ms window, prefer that alternative if the
        // old lock has been unobserved beyond the original continuity window.
        if(alternative!=null && now-lastLocked>MAX_GAP_MS)best=alternative;
        if(best==null)return null;
        lockedId=best.id;lastLocked=now;
        return new Result(best);
    }
}
