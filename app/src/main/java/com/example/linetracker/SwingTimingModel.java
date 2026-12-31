package com.example.linetracker;

import java.util.ArrayDeque;
import java.util.ArrayList;

/** Timing only. Coordinates are observed points in the 152x275 ROI. */
public final class SwingTimingModel {
    private static final long MAX_GAP_MS=75, NEW_PITCH_GAP_MS=600;
    private final ArrayDeque<Point> points=new ArrayDeque<>();
    private long lastSeen=-1;
    private boolean fired;
    private static final class Point {
        final long t;
        final double x,y,score;
        Point(long t,double x,double y,double score) {
            this.t=t; this.x=x; this.y=y; this.score=score;
        }
    }
    public static final class Decision {
        public final long dueMs, crossingMs;
        public final double etaMs, crossingX, residual;
        Decision(long dueMs,long crossingMs,double etaMs,double crossingX,double residual) {
            this.dueMs=dueMs; this.crossingMs=crossingMs; this.etaMs=etaMs;
            this.crossingX=crossingX; this.residual=residual;
        }
    }
    /** User feedback: -1 early, 0 on time, +1 late. */
    public static long adjustedLatency(long current, int feedback) {
        return Math.max(0,Math.min(150,current+Integer.signum(feedback)*5));
    }
    /** Bounded feedback adjustment. Opposite feedback clears momentum;
     * repeated same-direction ratings converge faster without unbounded gain. */
    public static final class ResponseCalibration {
        private int direction,run;
        public long rate(long current,int feedback){
            int sign=Integer.signum(feedback);
            if(sign==0){reset();return current;}
            boolean reversal=direction!=0 && sign!=direction;
            run=sign==direction?Math.min(3,run+1):1; direction=sign;
            // Reduce oscillation when consecutive ratings disagree.
            int step=reversal?3:(run==1?5:run==2?8:10);
            return Math.max(0,Math.min(150,current+sign*step));
        }
        public void reset(){direction=run=0;}
    }
    public void reset() { points.clear(); lastSeen=-1; fired=false; }
    public void missing(long now) {
        if(lastSeen>=0 && now-lastSeen>MAX_GAP_MS) points.clear();
        if(lastSeen>=0 && now-lastSeen>NEW_PITCH_GAP_MS) fired=false;
    }
    public void markFired() { fired=true; points.clear(); }
    public boolean fresh(long now) {
        return !fired && lastSeen>=0 && now>=lastSeen && now-lastSeen<=55;
    }
    public Decision observe(long t,double x,double y,double score,
                            double zoneLeft,double zoneRight,double targetY,long latencyMs) {
        if(!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(score)
                || x<0 || x>152 || y<0 || y>275 || score<.20) {
            missing(t); return null;
        }
        if(lastSeen>=0 && (t<=lastSeen || t-lastSeen>MAX_GAP_MS)) {
            points.clear();
            if(t-lastSeen>NEW_PITCH_GAP_MS) fired=false;
        }
        if(!points.isEmpty()) {
            Point p=points.peekLast();
            double dt=t-p.t, dx=x-p.x, dy=y-p.y;
            if(dt<=0 || dy < -2 || Math.hypot(dx,dy)>Math.min(110,2.8*dt)) points.clear();
        }
        lastSeen=t;
        if(fired) return null;
        points.addLast(new Point(t,x,y,score));
        while(points.size()>4) points.removeFirst();
        if(points.size()<3 || score<.30 || y>=targetY) return null;
        ArrayList<Point> a=new ArrayList<>(points);
        Point last=a.get(a.size()-1);
        double mt=0,mx=0,my=0,ms=0;
        for(Point p:a) { mt+=p.t-t; mx+=p.x; my+=p.y; ms+=p.score; }
        int n=a.size(); mt/=n; mx/=n; my/=n; ms/=n;
        if(ms<.47 || last.y-a.get(0).y<7) return null;
        double tt=0,tx=0,ty=0;
        for(Point p:a) {
            double d=(p.t-t)-mt;
            tt+=d*d; tx+=d*(p.x-mx); ty+=d*(p.y-my);
        }
        if(tt<1) return null;
        double vx=tx/tt, vy=ty/tt;
        if(vy<.08 || vy>3.5) return null;
        double error=0;
        for(Point p:a) {
            double d=(p.t-t)-mt;
            error=Math.max(error,Math.hypot(p.x-(mx+vx*d),p.y-(my+vy*d)));
        }
        if(error>Math.max(4,(last.y-a.get(0).y)*.20)) return null;
        double eta=(targetY-y)/vy;
        if(eta<0 || eta>180) return null;
        double crossingX=x+vx*eta;
        if(crossingX<zoneLeft || crossingX>zoneRight) return null;
        long crossing=t+Math.round(eta);
        return new Decision(crossing-Math.max(0,Math.min(150,latencyMs)),
                crossing,eta,crossingX,error);
    }
}
