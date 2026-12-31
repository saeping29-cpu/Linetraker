package com.example.linetracker;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Associates measured points over time. Returned coordinates always come from the current frame. */
final class BallTrackletSelector {
    static final class Observation {
        final long time;
        final int x, y;
        final double score;
        Observation(long time, int x, int y, double score) {
            this.time=time; this.x=x; this.y=y; this.score=score;
        }
    }
    private static final class Path {
        final ArrayList<Observation> points;
        final double penalty;
        Path(ArrayList<Observation> points, double penalty) {
            this.points=points; this.penalty=penalty;
        }
        Observation last() { return points.get(points.size()-1); }
        double rank() {
            double v=0;
            for(Observation o:points) v+=o.score-.20;
            return v+Math.min(points.size(),4)*.14-penalty;
        }
    }
    private static final class Frame {
        final long time;
        final List<Path> paths;
        Frame(long time, List<Path> paths) { this.time=time; this.paths=paths; }
    }
    private final ArrayDeque<Frame> history=new ArrayDeque<>();
    private List<Observation> selectedPoints=new ArrayList<>();
    private List<Observation> winner=new ArrayList<>();

    List<Observation> observations() { return selectedPoints; }
    void reset() {
        history.clear();
        selectedPoints=new ArrayList<>();
        winner=new ArrayList<>();
    }

    private static double extension(Path path, Observation c) {
        Observation a=path.last();
        long dt=c.time-a.time;
        if(dt<=0 || dt>75) return -1;
        double dx=c.x-a.x, dy=c.y-a.y, d=Math.hypot(dx,dy);
        if(d<3 || d>Math.min(135,2.8*dt) || dy<Math.max(1,Math.abs(dx)*.22)) return -1;
        double penalty=Math.max(0,dt-30)*.002;
        if(path.points.size()<2) return penalty;
        Observation b=path.points.get(path.points.size()-2);
        long dt0=a.time-b.time;
        double ux=a.x-b.x, uy=a.y-b.y, u=Math.hypot(ux,uy);
        double cos=Math.min(1, (ux*dx+uy*dy)/Math.max(1e-6,u*d));
        double speed=(d/dt)/(u/dt0);
        if(cos<.3 || speed<.35 || speed>5) return -1;
        return penalty+(1-cos)*.15+Math.abs(Math.log(speed))*.025;
    }

    // Used only to associate measured candidates. No calculated point is returned.
    private double distanceFromRecentMotion(Observation c) {
        if(winner.size()<2) return Double.POSITIVE_INFINITY;
        Observation a=winner.get(winner.size()-2), b=winner.get(winner.size()-1);
        long dt=c.time-b.time, dt0=b.time-a.time;
        if(dt<=0 || dt>55 || dt0<=0) return Double.POSITIVE_INFINITY;
        double x=b.x+(b.x-a.x)*(double)dt/dt0;
        double y=b.y+(b.y-a.y)*(double)dt/dt0;
        return Math.hypot(c.x-x,c.y-y);
    }

    Observation select(List<Observation> candidates, boolean banner, boolean sceneCut) {
        selectedPoints=new ArrayList<>();
        if(banner || sceneCut) reset();
        if(banner || candidates.isEmpty()) return null;
        long now=candidates.get(0).time;
        while(!history.isEmpty() && now-history.peekFirst().time>75) history.removeFirst();
        if(!winner.isEmpty() && now-winner.get(winner.size()-1).time>55) winner=new ArrayList<>();

        List<Path> current=new ArrayList<>();
        Path best=null;
        double bestQuality=-Double.MAX_VALUE;
        for(Observation c:candidates) {
            if(c.score<.20 || c.x<10 || c.x>141 || c.y<4 || c.y>270) continue;
            if(!winner.isEmpty()) {
                Observation last=winner.get(winner.size()-1);
                long dt=c.time-last.time;
                if(dt>0 && dt<=50 && Math.hypot(c.x-last.x,c.y-last.y)<3) continue;
            }
            ArrayList<Observation> single=new ArrayList<>(); single.add(c);
            Path chosen=new Path(single,0);
            for(Frame frame:history) for(Path p:frame.paths) {
                double extra=extension(p,c);
                if(extra<0) continue;
                ArrayList<Observation> pts=new ArrayList<>(p.points);
                pts.add(c);
                if(pts.size()>4) pts.remove(0);
                Path next=new Path(pts,Math.min(.30,p.penalty+extra));
                if(next.rank()>chosen.rank()) chosen=next;
            }
            current.add(chosen);
            int n=chosen.points.size();
            double travel=c.y-chosen.points.get(0).y, sum=0, min=1;
            for(Observation o:chosen.points) { sum+=o.score; min=Math.min(min,o.score); }
            double mean=sum/n, distance=distanceFromRecentMotion(c);
            boolean anchored=distance<=12 && n>=3;
            // Weak points may continue an established track, but cannot start one.
            if(c.score<(anchored ? .20 : .28)) continue;
            double q;
            if(n>=3 && travel>=7 && mean>=(anchored ? .34 : .40))
                q=mean+Math.min(n,4)*.07-chosen.penalty+Math.min(travel,35)*.002;
            else if(n==2 && travel>=8 && min>=.62) q=mean+.10-chosen.penalty;
            else continue;
            if(anchored) q+=.06*Math.max(0,1-distance/18);
            if(q>bestQuality) { bestQuality=q; best=chosen; }
        }
        history.addLast(new Frame(now,current));
        while(history.size()>5) history.removeFirst();
        if(best==null) return null;
        selectedPoints=new ArrayList<>(best.points);
        winner=new ArrayList<>(best.points);
        return best.last();
    }
}
