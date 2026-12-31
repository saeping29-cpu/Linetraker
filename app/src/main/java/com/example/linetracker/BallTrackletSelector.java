package com.example.linetracker;

import java.util.ArrayList;
import java.util.List;

/** Causal association of observed candidates. Coordinates are in the 152 x 275 ROI. */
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
    private List<Path> previous=new ArrayList<>(), older=new ArrayList<>();
    private List<Observation> selectedPoints=new ArrayList<>();
    List<Observation> observations() { return selectedPoints; }
    void reset() { previous.clear(); older.clear(); selectedPoints=new ArrayList<>(); }
    private static double extension(Path path, Observation c) {
        Observation a=path.last();
        long dt=c.time-a.time;
        if(dt<=0 || dt>55) return -1;
        double dx=c.x-a.x, dy=c.y-a.y, d=Math.hypot(dx,dy);
        if(d<3 || d>Math.min(100,2.8*dt) || dy<Math.max(1,Math.abs(dx)*.22)) return -1;
        if(path.points.size()<2) return 0;
        Observation b=path.points.get(path.points.size()-2);
        long dt0=a.time-b.time;
        double ux=a.x-b.x, uy=a.y-b.y, u=Math.hypot(ux,uy);
        double cos=(ux*dx+uy*dy)/Math.max(1e-6,u*d);
        double speed=(d/dt)/(u/dt0);
        if(cos<.3 || speed<.35 || speed>5) return -1;
        return (1-cos)*.15+Math.abs(Math.log(speed))*.025;
    }
    private static double quality(Path p) {
        double sum=0;
        for(Observation o:p.points) sum+=o.score;
        int n=p.points.size();
        double travel=p.last().y-p.points.get(0).y;
        return sum/n+Math.min(n,4)*.07-p.penalty+Math.min(travel,35)*.002;
    }
    Observation select(List<Observation> candidates, boolean banner, boolean sceneCut) {
        selectedPoints=new ArrayList<>();
        if(banner || sceneCut) reset();
        if(banner) return null;
        List<Path> current=new ArrayList<>();
        Path best=null;
        double bestQuality=-Double.MAX_VALUE;
        for(Observation c:candidates) {
            if(c.score<.20 || c.x<10 || c.x>141 || c.y<4 || c.y>270) continue;
            ArrayList<Observation> single=new ArrayList<>(); single.add(c);
            Path chosen=new Path(single,0);
            for(List<Path> group: java.util.Arrays.asList(older,previous)) {
                for(Path p:group) {
                    double extra=extension(p,c);
                    if(extra<0) continue;
                    ArrayList<Observation> pts=new ArrayList<>(p.points);
                    pts.add(c);
                    if(pts.size()>4) pts.remove(0);
                    Path next=new Path(pts,p.penalty+extra);
                    if(next.rank()>chosen.rank()) chosen=next;
                }
            }
            current.add(chosen);
            int n=chosen.points.size();
            double travel=c.y-chosen.points.get(0).y, sum=0, min=1;
            for(Observation o:chosen.points) { sum+=o.score; min=Math.min(min,o.score); }
            double mean=sum/n, q=-Double.MAX_VALUE;
            if(n>=3 && travel>=7 && mean>=.34) q=quality(chosen);
            else if(n==2 && travel>=8 && min>=.62) q=mean+.10-chosen.penalty;
            if(q>bestQuality) { bestQuality=q; best=chosen; }
        }
        older=previous; previous=current;
        if(best!=null) selectedPoints=new ArrayList<>(best.points);
        return best==null ? null : best.last();
    }
}
