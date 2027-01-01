package com.example.linetracker;

import java.util.*;

/** Lightweight causal multi-frame evidence tracker, not a pretrained TrackNet network.
 * Beam search retains weak observations only when a moving path explains them.
 * Current positions always correspond to actual, current-frame candidates. */
public final class TemporalBallTracker {
    static final int LIMIT=24, MAX_OBSERVATIONS=7;
    private final boolean earlyRecovery;
    private final boolean multiple;
    public TemporalBallTracker(){this(false,false);}
    public TemporalBallTracker(boolean earlyRecovery){this(earlyRecovery,false);}
    public TemporalBallTracker(boolean earlyRecovery,boolean multiple){this.earlyRecovery=earlyRecovery;this.multiple=multiple;}
    public static final class Sample {
        public final BallTrackletSelector.Observation point;
        public final double motion, diameter, stretch, axisX, axisY;
        public Sample(BallTrackletSelector.Observation p,double motion,double diameter,double stretch,double ax,double ay) {
            point=p;this.motion=motion;this.diameter=diameter;this.stretch=stretch;axisX=ax;axisY=ay;
        }
        double evidence(){return .60*point.score+.40*motion;}
    }
    public static final class Track {
        public final long id;
        public final List<Sample> samples;
        public final double strength;
        Track(long id,List<Sample> samples,double strength){this.id=id;this.samples=samples;this.strength=strength;}
        public List<BallTrackletSelector.Observation> points(){
            ArrayList<BallTrackletSelector.Observation> out=new ArrayList<>(samples.size());
            for(Sample s:samples)out.add(s.point);return out;
        }
    }
    static final class Path {
        final long id;
        final ArrayList<Sample> s;
        final double penalty;
        final double rank;
        Path(long id,ArrayList<Sample> s,double penalty){
            this.id=id;this.s=s;this.penalty=penalty;
            double sum=0;for(Sample a:s)sum+=a.evidence();
            var a=s.get(0).point;var b=last().point;
            rank=sum/s.size()+.11*Math.min(5,s.size())+.005*Math.min(45,Math.max(0,b.y-a.y))-penalty;
        }
        Sample last(){return s.get(s.size()-1);}
    }
    private List<Path> paths=new ArrayList<>();
    private long next=1,locked=-1,lastLocked=-1;
    public void reset(){paths.clear();locked=lastLocked=-1;}
    private boolean seed(Sample c,GameStrikeZoneDetector.Zone z) {
        var p=c.point;
        return p.score>=.38 && c.evidence()>=.42 && c.motion>=(earlyRecovery?.25:.15) &&
            p.y>=Math.max(4,z.top-48)&&p.y<=z.top+30 &&
            Math.abs(p.x-(z.left+z.right)*.5)<Math.max(25,(z.right-z.left)*.62);
    }
    private double extension(Path p,Sample c){
        var a=p.last().point;var b=c.point;long dt=b.time-a.time;
        if(dt<9||dt>(p.s.size()>=3?110:80)||b.score<.20||c.motion<.10)return -1;
        double dx=b.x-a.x,dy=b.y-a.y,d=Math.hypot(dx,dy);
        if(dy<.5||d>2.8*dt+4||Math.abs(dx)>Math.max(5,dy*1.65)||dy/dt<.035)return -1;
        double cost=.0015*Math.max(0,dt-35)+.026*Math.abs(dx)/Math.max(1,dy);
        if(p.s.size()>=2){
            var prev=p.s.get(p.s.size()-2).point;
            double oldDt=a.time-prev.time;
            if(oldDt<=0)return -1;
            double vx=(a.x-prev.x)/oldDt,vy=(a.y-prev.y)/oldDt;
            double ratio=(dy/dt)/Math.max(.035,vy);
            double ex=Math.abs(dx-vx*dt);
            if(ratio<.30||ratio>5.5||ex>6+.42*d)return -1;
            cost+=.035*Math.abs(Math.log(ratio))+.007*ex;
            // Low confidence points can extend a strong hypothesis, but not create one.
            if(b.score<.38 && (p.rank<.75||ex>5+.25*d||c.motion<.32))return -1;
        }else if(b.score<(earlyRecovery?.30:.38)||c.evidence()<.40)return -1;
        if(c.stretch>=1.8&&Double.isFinite(c.axisX)&&d>=5&&Math.abs(dx*c.axisX+dy*c.axisY)/d<.65)return -1;
        return cost;
    }
    private boolean eligible(Path p) {
        int n=p.s.size();if(n<2)return false;
        var a=p.s.get(0).point;var b=p.last().point;
        if(b.time-a.time<12||b.y-a.y<(earlyRecovery?2:3))return false;
        double sum=0;int strong=0,moving=0,anchor=0;
        for(Sample s:p.s){sum+=s.evidence();if(s.point.score>=.55)strong++;if(s.motion>=.40)moving++;if(s.motion>=.35&&(s.point.score>=.70||s.motion>=.67))anchor++;}
        if(n==2){
            if(!earlyRecovery)return strong>=1&&sum/n>=.64&&moving==2&&anchor>=2;
            return strong>=1&&sum/n>=.62&&moving==2&&anchor>=1&&
                (anchor>=2||b.y-a.y>=4);
        }
        return strong>=1&&anchor>=2&&sum/n>=.52&&moving>=Math.min(n,2)&&p.rank>=.77;
    }
    public Track update(List<Sample> samples,GameStrikeZoneDetector.Zone z,long now){
        if(z==null){reset();return null;}
        if(lastLocked>=0&&(now<lastLocked||now-lastLocked>110))locked=-1;
        ArrayList<Path> pool=new ArrayList<>();
        for(Path p:paths)if(now>=p.last().point.time&&now-p.last().point.time<=110)pool.add(p);
        for(Sample s:samples){
            var o=s.point;
            if(o.time!=now||!Double.isFinite(o.score)||o.x<0||o.x>=152||o.y<0||o.y>=275)continue;
            // Keep several distinct parents for a current observation in
            // multi-hypothesis mode. The legacy mode keeps one parent.
            int budget=multiple?3:1;
            Path[] parents=new Path[budget];double[] costs=new double[budget],ranks=new double[budget];
            Arrays.fill(ranks,-1e9);
            for(Path p:paths){
                double cost=extension(p,s);if(cost<0)continue;
                double rank=p.rank-cost+(p.id==locked?.12:0);
                int at=budget-1;if(rank<=ranks[at])continue;
                while(at>0&&rank>ranks[at-1]){
                    ranks[at]=ranks[at-1];parents[at]=parents[at-1];costs[at]=costs[at-1];at--;
                }
                ranks[at]=rank;parents[at]=p;costs[at]=cost;
            }
            for(int k=0;k<budget;k++){
                Path best=parents[k];if(best==null)continue;
                var list=new ArrayList<>(best.s);list.add(s);
                while(list.size()>MAX_OBSERVATIONS||now-list.get(0).point.time>230)list.remove(0);
                pool.add(new Path(best.id,list,.70*best.penalty+costs[k]));
            }
            if(seed(s,z))pool.add(new Path(next++,new ArrayList<>(List.of(s)),0));
        }
        pool.sort(Comparator.comparingDouble((Path p)->p.rank+(p.id==locked?.24:0)).reversed());
        ArrayList<Path> kept=new ArrayList<>();
        for(Path p:pool){
            boolean duplicate=false;
            for(Path k:kept){
                var a=k.last().point;var b=p.last().point;
                boolean sameHistory=true;
                if(multiple && k.s.size()>=2 && p.s.size()>=2){
                    var ka=k.s.get(k.s.size()-2).point;var pa=p.s.get(p.s.size()-2).point;
                    sameHistory=k.id==p.id&&ka.time==pa.time&&Math.hypot(ka.x-pa.x,ka.y-pa.y)<2.4;
                }
                if(a.time==b.time&&Math.hypot(a.x-b.x,a.y-b.y)<2.4&&k.s.size()>=p.s.size()&&sameHistory){
                    duplicate=true;break;
                }
            }
            if(!duplicate)kept.add(p);
            if(kept.size()>=LIMIT)break;
        }
        paths=kept;
        Path best=null,other=null;
        for(Path p:paths){
            if(p.last().point.time!=now||!eligible(p))continue;
            if(locked>=0&&p.id!=locked&&now-lastLocked<75)continue;
            if(best==null){best=p;continue;}
            var a=p.last().point;var b=best.last().point;
            if(a.time==b.time&&Math.hypot(a.x-b.x,a.y-b.y)>4){other=p;break;}
        }
        if(best==null)return null;
        if(other!=null&&best.id!=locked&&other.rank>=best.rank-(multiple?.08:.12))return null;
        if(!earlyRecovery||best.s.size()>=3){locked=best.id;lastLocked=now;}
        return new Track(best.id,new ArrayList<>(best.s),best.rank);
    }
}
