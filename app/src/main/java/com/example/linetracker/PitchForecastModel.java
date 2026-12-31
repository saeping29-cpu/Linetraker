package com.example.linetracker;

import java.util.ArrayDeque;
import java.util.ArrayList;

/** Timing/trajectory only. All inputs are measured ball positions from the unchanged detector. */
public final class PitchForecastModel {
    public enum Call { STRIKE, BALL, UNCERTAIN }
    public static final long MAX_FRAME_AGE_MS=65;
    private static final long MAX_GAP=110, NEW_PITCH_GAP=500, WINDOW=210;
    private static final int MAX_POINTS=7;
    private final ArrayDeque<Point> points=new ArrayDeque<>();
    private long lastSeen=-1, pitchId=0;
    private Forecast observedCrossing;
    private static final class Point {
        final long t; final double x,y,score;
        Point(long t,double x,double y,double score){this.t=t;this.x=x;this.y=y;this.score=score;}
    }
    public static final class Forecast {
        public final long pitchId, firstMs, observedAtMs, crossingMs;
        public final double targetY,crossingX,xUncertainty,etaMs,residual,velocityY,accelerationY;
        public final int samples;
        public final Call call;
        public final boolean crossed;
        Forecast(long pitchId,long firstMs,long observedAtMs,long crossingMs,double targetY,
                 double crossingX,double xUncertainty,double etaMs,double residual,
                 double velocityY,double accelerationY,int samples,Call call,boolean crossed) {
            this.pitchId=pitchId;this.firstMs=firstMs;this.observedAtMs=observedAtMs;
            this.crossingMs=crossingMs;this.targetY=targetY;this.crossingX=crossingX;
            this.xUncertainty=xUncertainty;this.etaMs=etaMs;this.residual=residual;
            this.velocityY=velocityY;this.accelerationY=accelerationY;this.samples=samples;
            this.call=call;this.crossed=crossed;
        }
    }
    public void reset(){points.clear();lastSeen=-1;observedCrossing=null;}
    public void missing(long now){
        if(lastSeen>=0 && now-lastSeen>MAX_GAP){points.clear();observedCrossing=null;}
    }
    private static double sq(double x){return x*x;}
    private static double clamp(double x,double lo,double hi){return Math.max(lo,Math.min(hi,x));}
    private static Call classify(double x,double error,double left,double right){
        if(x-error>=left && x+error<=right)return Call.STRIKE;
        if(x+error<left || x-error>right)return Call.BALL;
        return Call.UNCERTAIN;
    }
    public Forecast observe(long t,double x,double y,double score,double left,double right,double targetY){
        if(!Double.isFinite(x)||!Double.isFinite(y)||!Double.isFinite(score)
            || x<0||x>152||y<0||y>275||score<.20||!Double.isFinite(targetY)
            || !Double.isFinite(left)||!Double.isFinite(right)||left>=right
            || targetY<=0||targetY>275) {missing(t);return null;}
        if(lastSeen>=0 && t<=lastSeen)return null;
        if(lastSeen<0 || t-lastSeen>NEW_PITCH_GAP){pitchId++;points.clear();observedCrossing=null;}
        else if(t-lastSeen>MAX_GAP){points.clear();observedCrossing=null;}
        Point prev=points.peekLast();
        if(prev!=null){
            double dt=t-prev.t,dx=x-prev.x,dy=y-prev.y;
            if(dy< -5 || Math.hypot(dx,dy)>3.6*dt+10 || Math.abs(dx)>1.9*dt+8){
                points.clear();observedCrossing=null;prev=null;
            }
        }
        lastSeen=t;
        points.addLast(new Point(t,x,y,score));
        while(points.size()>MAX_POINTS || t-points.peekFirst().t>WINDOW)points.removeFirst();
        if(observedCrossing!=null && Math.abs(observedCrossing.targetY-targetY)>.001)observedCrossing=null;
        if(y>=targetY){
            // Crossing already observed: retain the estimate for display only, never schedule a late tap.
            if(prev!=null && prev.y<targetY && y>prev.y && points.size()>=3){
                double f=(targetY-prev.y)/(y-prev.y);
                double cx=prev.x+f*(x-prev.x);
                double e=3+Math.abs(x-prev.x)*.08;
                long cross=prev.t+Math.round(f*(t-prev.t));
                observedCrossing=new Forecast(pitchId,points.peekFirst().t,t,cross,targetY,cx,e,0,0,
                    (y-prev.y)/(t-prev.t),0,points.size(),classify(cx,e,left,right),true);
            }
            return observedCrossing;
        }
        if(observedCrossing!=null){return null;}
        if(points.size()<3)return null;
        ArrayList<Point> a=new ArrayList<>(points);
        Point first=a.get(0), last=a.get(a.size()-1);
        double travel=last.y-first.y,span=last.t-first.t;
        if(span<25 || travel<8 || score<.23)return null;
        // Recent samples carry more weight, while confidence limits weak candidates' influence.
        double sw=0,sy=0,sx=0,scoreSum=0;
        double s2=0,s3=0,s4=0,by1=0,by2=0,yy=0;
        for(Point p:a){
            double u=(p.t-t)/100.0, w=(.30+.70*p.score)*Math.exp(u*.65);
            double dy=p.y-y;
            sw+=w;sy+=w*p.y;sx+=w*p.x;scoreSum+=p.score;
            s2+=w*u*u;s3+=w*u*u*u;s4+=w*u*u*u*u;
            by1+=w*u*dy;by2+=w*u*u*dy;yy+=w*dy*dy;
        }
        if(scoreSum/a.size()<.40 || s2<1e-5)return null;
        double lv=by1/s2, v=lv, q=0;
        if(lv<8 || lv>350)return null;
        double linearSse=Math.max(0,yy-2*lv*by1+lv*lv*s2);
        double det=s2*s4-s3*s3;
        // y(t)=y_now + v*t + q*t^2, t measured in units of 100ms.
        // Accept positive acceleration only when it materially improves the measured fit.
        if(a.size()>=4 && span>=45 && det>1e-6){
            double cv=(by1*s4-by2*s3)/det, cq=(by2*s2-by1*s3)/det;
            if(cv>=lv && cv<=350 && cq>=0 && cq<=100 && cv+2*cq*((first.t-t)/100.0)>=-10){
                double err=Math.max(0,yy-2*cv*by1-2*cq*by2+cv*cv*s2+2*cv*cq*s3+cq*cq*s4);
                if(err+1<linearSse*.82){v=cv;q=cq;}
            }
        }
        double err=0;
        for(Point p:a){double u=(p.t-t)/100.0;err=Math.max(err,Math.abs(p.y-(y+v*u+q*u*u)));}
        if(err>Math.max(5.0,travel*.22))return null;
        double distance=targetY-y;
        double eta=100*(q>1e-6?2*distance/(v+Math.sqrt(v*v+4*q*distance)):distance/v);
        if(!Double.isFinite(eta)||eta<=0||eta>260)return null;
        // In rendered perspective x(y), rather than x(t), is less sensitive to acceleration.
        double my=sy/sw,mx=sx/sw,vy=0,cov=0;
        for(Point p:a){
            double u=(p.t-t)/100.0,w=(.30+.70*p.score)*Math.exp(u*.65);
            vy+=w*sq(p.y-my);cov+=w*(p.y-my)*(p.x-mx);
        }
        if(vy<1e-4)return null;
        double slope=cov/vy;
        if(Math.abs(slope)>2.0)return null;
        double crossX=mx+slope*(targetY-my), xSse=0,maxXErr=0;
        for(Point p:a){
            double u=(p.t-t)/100.0,w=(.30+.70*p.score)*Math.exp(u*.65);
            double ex=p.x-(mx+slope*(p.y-my));xSse+=w*ex*ex;maxXErr=Math.max(maxXErr,Math.abs(ex));
        }
        if(maxXErr>Math.max(7,travel*.23))return null;
        double sigma=Math.max(1.7,Math.sqrt(xSse/sw));
        double uncertainty=2.2+sigma*Math.sqrt(1+sq(targetY-my)*sw/vy)/Math.sqrt(a.size())+distance*.025;
        uncertainty=clamp(uncertainty,3,60);
        return new Forecast(pitchId,first.t,t,t+Math.round(eta),targetY,crossX,uncertainty,eta,err,
            v/100,q/5000,a.size(),classify(crossX,uncertainty,left,right),false);
    }
}
