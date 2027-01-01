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
    /** Learns a bounded effective timing correction, separate from the base delay.
     * Buckets use projected approach speed, not real mph or pitch name. */
    public static final class AdaptiveResponse {
        private final int[] offset=new int[3],count=new int[3];
        public static int bucket(double speed){return speed<.35?0:speed<.75?1:2;}
        public void load(int b,int v,int n){offset[b]=Math.max(-60,Math.min(60,v));count[b]=Math.max(0,Math.min(1000,n));}
        public int offset(int b){return offset[b];}
        public int count(int b){return count[b];}
        public long effective(long base,double speed){
            int b=bucket(speed),sum=0,n=0;
            for(int i=0;i<3;i++)if(i!=b&&count[i]>0){sum+=offset[i];n++;}
            int correction=count[b]>0?offset[b]:(n==0?0:Math.round(sum/(2f*n)));
            return Math.max(0,Math.min(150,base+correction));
        }
        public void rate(long base,double speed,int feedback){
            int b=bucket(speed);
            if(count[b]==0)offset[b]=(int)(effective(base,speed)-base);
            if(feedback!=0)offset[b]=Math.max(-60,Math.min(60,offset[b]+Integer.signum(feedback)*4));
            count[b]=Math.min(1000,count[b]+1);
        }
        public void reset(){java.util.Arrays.fill(offset,0);java.util.Arrays.fill(count,0);}
    }
    /** Stable, newly appearing timing label matched to one sent gesture.
     * 0=unknown, 1=early, 2=on-time, 3=late. */
    public static final class FeedbackGate {
        private long id=-1,first=-1,last=-1;
        private int label,frames;
        private boolean clear,consumed;
        public void reset(){id=first=last=-1;label=frames=0;clear=consumed=false;}
        public int observe(long ticket,long sent,long crossing,long now,int match){
            if(last>=0&&(now<=last||now-last>180)){label=frames=0;first=-1;clear=false;}
            last=now;
            if(ticket!=id){id=ticket;consumed=false;frames=0;first=-1;label=0;}
            if(match==0){clear=true;label=frames=0;first=-1;return 0;}
            if(ticket<0){clear=false;label=frames=0;return 0;}
            if(match!=label){label=match;frames=1;first=now;}else frames++;
            if(consumed||!clear||frames<2||now-first<25||first<sent||
                first<crossing-30||now<sent+250||now>crossing+2000)return 0;
            consumed=true;clear=false;return label;
        }
    }
    /** Reject visually indistinguishable templates and ambiguous matches. */
    public static final class FeedbackTemplates {
        private final byte[][] items;
        public FeedbackTemplates(byte[] early,byte[] good,byte[] late){
            items=new byte[][]{early,good,late};
        }
        private static double distance(byte[] a,byte[] b){
            if(a==null||b==null||a.length!=b.length||a.length==0)return Double.POSITIVE_INFINITY;
            double d=0;for(int i=0;i<a.length;i++)d+=Math.abs((a[i]&255)-(b[i]&255));return d/a.length;
        }
        public boolean ready(){
            for(int i=0;i<3;i++){
                if(items[i]==null||items[i].length!=864)return false;
                for(int j=0;j<i;j++)if(distance(items[i],items[j])<14)return false;
            }
            return true;
        }
        public int match(byte[] frame){
            if(!ready()||frame==null||frame.length!=864)return 0;
            double best=Double.POSITIVE_INFINITY,second=best;int id=0;
            for(int i=0;i<3;i++){double d=distance(frame,items[i]);
                if(d<best){second=best;best=d;id=i+1;}else second=Math.min(second,d);}
            return best<=18&&second-best>=9?id:0;
        }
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
