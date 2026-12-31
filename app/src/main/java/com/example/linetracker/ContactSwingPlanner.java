package com.example.linetracker;

import java.util.ArrayDeque;

/** Timing for the optional contact-first mode. Uses measured ball points only.
 * A pitch is attempted at most once, including when the gesture is rejected.
 */
public final class ContactSwingPlanner {
    private static final long MAX_GAP=90, NEW_PITCH_GAP=350, MAX_AGE=90, MAX_LATE=25;
    private static final class Point {
        final long t; final double x,y,score;
        Point(long t,double x,double y,double score){this.t=t;this.x=x;this.y=y;this.score=score;}
    }
    public static final class Plan {
        public final long pitchId,observedMs,crossingMs,dispatchMs,inputDelayMs;
        public final boolean immediateFallback;
        private Plan(long id,long observed,long crossing,long dispatch,long delay,boolean fallback){
            pitchId=id;observedMs=observed;crossingMs=crossing;dispatchMs=dispatch;
            inputDelayMs=delay;immediateFallback=fallback;
        }
    }
    private final ArrayDeque<Point> points=new ArrayDeque<>();
    private long id=0,last=-1;
    private boolean fired;

    public void reset(){points.clear();last=-1;fired=false; /* keep IDs unique */}
    public void markAttempt(long pitchId){if(pitchId==id)fired=true;}
    public void observe(long t,double x,double y,double score){
        if(!Double.isFinite(x)||!Double.isFinite(y)||!Double.isFinite(score)||
           x<0||x>152||y<0||y>275||score<.20)return;
        if(last>=0 && t<=last)return;
        if(last<0 || t-last>NEW_PITCH_GAP){
            points.clear();id++;fired=false;
        } else if(t-last>MAX_GAP)points.clear();
        Point p=points.peekLast();
        if(p!=null){
            double dt=t-p.t,dx=x-p.x,dy=y-p.y;
            if(dy< -4 || Math.hypot(dx,dy)>3.6*dt+10 || Math.abs(dx)>1.9*dt+8){
                // Discontinuous observations cannot create a second attempt on this pitch.
                points.clear();
            }
        }
        last=t;points.addLast(new Point(t,x,y,score));
        while(points.size()>5 || t-points.peekFirst().t>110)points.removeFirst();
    }
    public Plan plan(long now,double targetY,long inputDelay){
        if(fired || points.isEmpty() || !Double.isFinite(targetY) || now<last || now-last>MAX_AGE)return null;
        long delay=Math.max(0,Math.min(150,inputDelay));
        Point end=points.peekLast(),first=points.peekFirst();
        double span=end.t-first.t,travel=end.y-first.y;
        if(points.size()>=2 && span>=8 && travel>=3){
            double sw=0,mt=0,my=0;
            for(Point p:points){double w=Math.min(1,p.score);sw+=w;mt+=w*(p.t-end.t);my+=w*p.y;}
            mt/=sw;my/=sw;
            double tt=0,ty=0;
            for(Point p:points){
                double w=Math.min(1,p.score),dt=p.t-end.t-mt;
                tt+=w*dt*dt;ty+=w*dt*(p.y-my);
            }
            if(tt>0){
                double v=ty/tt,err=0;
                for(Point p:points){
                    double e=p.y-(my+v*(p.t-end.t-mt));err+=Math.min(1,p.score)*e*e;
                }
                err=Math.sqrt(err/sw);
                if(v>=.04 && v<=3.5 && err<=Math.max(5,travel*.35)){
                    double eta=(targetY-(my-v*mt))/v;
                    if(Double.isFinite(eta) && eta>=-MAX_LATE && eta<=350){
                        long crossing=end.t+Math.round(eta);
                        if(now-crossing<=MAX_LATE && end.y<=targetY+6)
                            return new Plan(id,end.t,crossing,crossing-delay,delay,false);
                    }
                }
            }
        }
        // A strong, fresh observation just before the target can still request an immediate tap.
        if(end.score>=.72 && targetY-end.y>=0 && targetY-end.y<=12 && now-end.t<=60)
            return new Plan(id,end.t,-1,now,delay,true);
        return null;
    }
}
